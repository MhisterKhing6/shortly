package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Movement;
import shortly.mandmcorp.dev.shortly.model.people.Probation;
import shortly.mandmcorp.dev.shortly.model.people.SalaryChange;

/** Part J moves (HR-021, HR-022) with round-2 orientation. */
@Service
@RequiredArgsConstructor
public class MoveService {

    public static final List<String> KINDS = List.of("TRANSFER", "PROMOTION", "ACTING", "ROLE_CHANGE");

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final PeopleQueries queries;
    private final EmployeeService employees;
    private final RetaliationService retaliation;
    private final SuccessionService succession;

    public List<Movement> list(String status, String officeId) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.orOperator(Criteria.where("fromOfficeId").is(office), Criteria.where("toOfficeId").is(office));
        if (status != null && !status.isBlank()) cr.and("status").is(status);
        List<Movement> out = mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "proposedAt")), Movement.class);
        Map<String, String> names = new java.util.HashMap<>();
        for (Movement m : out) {
            if (m.getFromOfficeName() == null) m.setFromOfficeName(names.computeIfAbsent(String.valueOf(m.getFromOfficeId()), k -> officeName(m.getFromOfficeId())));
            if (m.getToOfficeName() == null) m.setToOfficeName(names.computeIfAbsent(String.valueOf(m.getToOfficeId()), k -> officeName(m.getToOfficeId())));
            if (!"COMPLETED".equals(m.getStatus()) && !"CANCELLED".equals(m.getStatus())) {
                Employee e = core.employee(m.getEmployeeId());
                if (e != null) m.setAccountability(queries.accountability(e));
            }
        }
        return out;
    }

    public Movement propose(PeopleRequests.MoveBody b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        Map<String, String> p = new java.util.LinkedHashMap<>();
        if (b.getKind() == null || !KINDS.contains(b.getKind())) p.put("kind", "Choose the kind of move");
        if (PeopleRules.blank(b.getReason())) p.put("reason", "Give the reason");
        LocalDate eff = PeopleRules.parseDate(b.getEffectiveOn());
        if (eff == null) p.put("effectiveOn", "Choose the effective date");
        if ("ACTING".equals(b.getKind())) {
            LocalDate ends = PeopleRules.parseDate(b.getEndsOn());
            if (ends == null) p.put("endsOn", "An acting appointment needs an end date");
            else if (eff != null && !ends.isAfter(eff)) p.put("endsOn", "The end date must be after the effective date");
        }
        String toOffice = PeopleRules.blank(b.getToOfficeId()) ? e.getOfficeId() : b.getToOfficeId();
        if ("TRANSFER".equals(b.getKind()) && Objects.equals(toOffice, e.getOfficeId())) p.put("toOfficeId", "Choose a different station");
        String toRole = PeopleRules.blank(b.getToRole()) ? e.getRole() : b.getToRole();
        if (!PeopleRules.ROLES.contains(toRole)) p.put("toRole", "Choose the role");
        if (!"TRANSFER".equals(b.getKind()) && b.getKind() != null && Objects.equals(toRole, e.getRole()) && PeopleRules.blank(b.getNewJobTitle())) {
            p.put("toRole", "Choose the new role or title");
        }
        PeopleAccess.checkFields(p);
        if (b.getNewSalary() != null) access.requireAdmin(c, "Only HQ can set pay.");
        Office to = core.office(toOffice);
        if (to == null || !Objects.equals(to.getCompanyId(), c.companyId())) throw PeopleAccess.bad("toOfficeId", "Station not found");
        if (mongo.exists(new Query(Criteria.where("employeeId").is(e.getId()).and("status").in("PROPOSED", "APPROVED")), Movement.class)) {
            throw PeopleAccess.conflict(e.getName() + " already has an open move.");
        }
        Movement m = mongo.insert(Movement.builder().companyId(c.companyId()).employeeId(e.getId()).employeeName(e.getName()).kind(b.getKind())
                .fromOfficeId(e.getOfficeId()).fromOfficeName(e.getOfficeName()).toOfficeId(toOffice).toOfficeName(to.getName()).fromRole(e.getRole()).toRole(toRole).newJobTitle(b.getNewJobTitle())
                .effectiveOn(eff.toString()).endsOn(b.getEndsOn()).reason(b.getReason().trim()).newSalary(b.getNewSalary())
                .status("PROPOSED").proposedByName(c.name()).proposedAt(System.currentTimeMillis()).accountability(queries.accountability(e)).build());
        core.timeline(e, "Move proposed: " + b.getKind().toLowerCase().replace('_', ' ') + " from " + eff, c.name());
        retaliation.check(e, "TRANSFER", "Move proposed: " + b.getKind() + " to " + to.getName(), c.name());
        return m;
    }

    private String officeName(String id) {
        Office o = core.office(id);
        return o == null ? null : o.getName();
    }

    private Movement move(PeopleAccess.Caller c, String id) {
        Movement m = mongo.findById(id, Movement.class);
        PeopleAccess.requireStation(c, m != null, m == null ? null : m.getCompanyId(), "Move", m == null ? null : m.getFromOfficeId(), m == null ? null : m.getToOfficeId());
        return m;
    }

    public Movement decide(String id, PeopleRequests.DecisionBody b) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can approve or decline a move.");
        Movement m = move(c, id);
        if (!"PROPOSED".equals(m.getStatus())) throw PeopleAccess.conflict("This move is already " + m.getStatus().toLowerCase() + ".");
        if (b == null || b.getApprove() == null) throw PeopleAccess.bad("approve", "Approve or decline the move");
        if (!b.getApprove() && PeopleRules.blank(b.getNote())) throw PeopleAccess.bad("note", "Say why the move is declined");
        m.setStatus(b.getApprove() ? "APPROVED" : "CANCELLED");
        m.setApprovedByName(c.name());
        m.setApprovedAt(System.currentTimeMillis());
        m.setDecisionNote(b.getNote());
        core.timeline(core.employee(m.getEmployeeId()), "Move " + (b.getApprove() ? "approved" : "declined") + (PeopleRules.blank(b.getNote()) ? "" : ": " + b.getNote()), c.name());
        return mongo.save(m);
    }

    public Movement clearance(String id, PeopleRequests.ClearanceBody b) {
        PeopleAccess.Caller c = access.staff();
        Movement m = move(c, id);
        if (!"PROPOSED".equals(m.getStatus()) && !"APPROVED".equals(m.getStatus())) throw PeopleAccess.conflict("This move is closed.");
        ExitService.applyClearance(c, b, m.getClearance(), m.getWaived(), false, null);
        core.timeline(core.employee(m.getEmployeeId()), "Move clearance: " + b.getKey() + (b.getWaiveReason() != null ? " waived" : ""), c.name());
        return mongo.save(m);
    }

    public Movement complete(String id, PeopleRequests.HandoverBody b) {
        PeopleAccess.Caller c = access.staff();
        Movement m = move(c, id);
        if (!"APPROVED".equals(m.getStatus())) throw PeopleAccess.conflict("Only an approved move can be completed.");
        if (PeopleRules.today().isBefore(PeopleRules.parseDate(m.getEffectiveOn()))) throw PeopleAccess.badRequest("The move takes effect on " + m.getEffectiveOn() + ".");
        if (b == null || PeopleRules.blank(b.getHandoverNote())) throw PeopleAccess.bad("handoverNote", "Write the handover note");
        Employee e = core.employee(m.getEmployeeId());
        PeopleAccess.requireWritable(e);
        var a = queries.accountability(e);
        List<String> missing = ExitService.outstanding(false, a, m.getClearance(), m.getWaived(), true);
        if (!missing.isEmpty()) throw PeopleAccess.badRequest("Still outstanding: " + String.join("; ", missing) + ".");
        long now = System.currentTimeMillis();
        Office to = core.office(m.getToOfficeId());
        e.setOfficeId(m.getToOfficeId());
        e.setOfficeName(to == null ? e.getOfficeName() : to.getName());
        e.setRole(m.getToRole());
        if (!PeopleRules.blank(m.getNewJobTitle())) e.setJobTitle(m.getNewJobTitle());
        else if (!Objects.equals(m.getFromRole(), m.getToRole())) e.setJobTitle(PeopleCore.defaultTitle(m.getToRole()));
        if ("ACTING".equals(m.getKind())) {
            e.setPreviousStatus(e.getStatus());
            e.setStatus("ACTING");
        }
        if (m.getNewSalary() != null) {
            mongo.insert(SalaryChange.builder().companyId(e.getCompanyId()).employeeId(e.getId()).at(now).effectiveOn(m.getEffectiveOn())
                    .from(e.getMonthlySalary()).to(m.getNewSalary()).allowancesFrom(e.getAllowances()).allowancesTo(e.getAllowances())
                    .reason(m.getKind().toLowerCase() + ": " + m.getReason()).approvedByName(m.getApprovedByName()).build());
            e.setMonthlySalary(m.getNewSalary());
        }
        core.save(e);
        core.switchLogin(e);
        mongo.updateMulti(new Query(Criteria.where("employeeId").is(e.getId())), new Update().set("officeId", e.getOfficeId()), Probation.class);
        m.setStatus("COMPLETED");
        m.setHandoverNote(b.getHandoverNote().trim());
        m.setCompletedAt(now);
        m.setAccountability(a);
        m.getClearance().put("access", new Employee.Stamp(now, c.name()));
        if ("PROMOTION".equals(m.getKind())) m.setReviewOn(PeopleRules.today().plusMonths(3).toString());
        mongo.save(m);
        core.timeline(e, "Move completed: now " + e.getJobTitle() + " at " + e.getOfficeName(), c.name());
        if ("ACTING".equals(m.getKind())) succession.autoTestFromActing(e, m, c.name());
        return m;
    }

    public Movement orientation(String id, PeopleRequests.OrientationBody b) {
        PeopleAccess.Caller c = access.staff();
        Movement m = move(c, id);
        if (!"COMPLETED".equals(m.getStatus())) throw PeopleAccess.badRequest("Orientation is recorded after the move completes.");
        if (c.isManager() && !c.officeId().equals(m.getToOfficeId())) throw PeopleAccess.forbidden("The receiving station records the orientation.");
        if (b == null || PeopleRules.blank(b.getNote())) throw PeopleAccess.bad("note", "Say what the orientation covered");
        m.setOrientation(new Movement.Orientation(System.currentTimeMillis(), c.name(), b.getNote().trim()));
        core.timeline(core.employee(m.getEmployeeId()), "Orientation at the new station recorded", c.name());
        return mongo.save(m);
    }
}
