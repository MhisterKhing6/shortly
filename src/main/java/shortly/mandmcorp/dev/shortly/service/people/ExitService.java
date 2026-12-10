package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.Accountability;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Exit;
import shortly.mandmcorp.dev.shortly.model.people.LeaveRequest;
import shortly.mandmcorp.dev.shortly.model.people.Waiver;

/** Part J: exits and their clearance (HR-025). */
@Service
@RequiredArgsConstructor
public class ExitService {

    public static final List<String> TYPES = List.of("RESIGNATION", "END_OF_CONTRACT", "TERMINATION", "DISMISSAL", "REDUNDANCY",
            "RETIREMENT", "MUTUAL_AGREEMENT", "DEATH");
    /** Exits that don't trigger the fairness check (round 2). */
    private static final Set<String> NO_WATCH = Set.of("RESIGNATION", "END_OF_CONTRACT", "RETIREMENT", "DEATH");

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final PeopleQueries queries;
    private final EmployeeService employees;
    private final RetaliationService retaliation;

    public List<Exit> list(String status, String officeId) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (status != null && !status.isBlank()) cr.and("status").is(status);
        List<Exit> out = mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "createdAt")), Exit.class);
        out.forEach(this::refresh);
        return out;
    }

    /** While open, the accountability is live. */
    private Exit refresh(Exit x) {
        if (x.getOfficeName() == null && x.getOfficeId() != null) {
            var o = core.office(x.getOfficeId());
            x.setOfficeName(o == null ? null : o.getName());
        }
        if ("OPEN".equals(x.getStatus())) {
            Employee e = core.employee(x.getEmployeeId());
            if (e != null) x.setAccountability(queries.accountability(e));
        }
        return x;
    }

    public Exit create(PeopleRequests.ExitBody b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        return open(c, e, b.getType(), b.getNoticeOn(), b.getFinalDay(), b.getReason(), b.getDocumentUrl(), true);
    }

    /** Opens an exit (also used by probation SEPARATE and disciplinary DISMISSAL). */
    public Exit open(PeopleAccess.Caller c, Employee e, String type, String noticeOn, String finalDay, String reason, String documentUrl, boolean checkAdmin) {
        java.util.Map<String, String> p = new java.util.LinkedHashMap<>();
        if (type == null || !TYPES.contains(type)) p.put("type", "Choose the type of exit");
        LocalDate notice = PeopleRules.parseDate(noticeOn), fin = PeopleRules.parseDate(finalDay);
        if (notice == null) p.put("noticeOn", "Choose the notice date");
        if (fin == null) p.put("finalDay", "Choose the final day");
        else if (notice != null && fin.isBefore(notice)) p.put("finalDay", "The final day must be on or after the notice date");
        PeopleAccess.checkFields(p);
        if (checkAdmin && ("TERMINATION".equals(type) || "DISMISSAL".equals(type))) access.requireAdmin(c, "Only HQ can start a termination or dismissal.");
        if (core.openExit(e.getId()) != null) throw PeopleAccess.conflict(e.getName() + " already has an open exit.");
        long now = System.currentTimeMillis();
        Exit x = mongo.insert(Exit.builder().companyId(e.getCompanyId()).employeeId(e.getId()).employeeName(e.getName()).officeId(e.getOfficeId()).officeName(e.getOfficeName())
                .type(type).noticeOn(noticeOn).finalDay(finalDay).reason(reason).documentUrl(documentUrl)
                .accountability(queries.accountability(e)).status("OPEN").createdAt(now).createdByName(c.name()).build());
        e.setStatus("NOTICE");
        core.save(e);
        // Leave after the final day is cancelled.
        for (LeaveRequest l : mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("status").in("PENDING", "APPROVED")
                .and("from").gt(finalDay)), LeaveRequest.class)) {
            l.setStatus("CANCELLED");
            l.setCancelReason("Exit: final day " + finalDay);
            mongo.save(l);
        }
        core.timeline(e, "Exit started (" + type.toLowerCase().replace('_', ' ') + "), final day " + finalDay, c.name());
        if (!NO_WATCH.contains(type)) retaliation.check(e, "EXIT", "Exit started: " + type, c.name());
        return x;
    }

    private Exit exit(PeopleAccess.Caller c, String id) {
        Exit x = mongo.findById(id, Exit.class);
        PeopleAccess.requireStation(c, x != null, x == null ? null : x.getCompanyId(), "Exit", x == null ? null : x.getOfficeId());
        return x;
    }

    public Exit update(String id, PeopleRequests.ExitUpdate b) {
        PeopleAccess.Caller c = access.staff();
        Exit x = exit(c, id);
        if (!"OPEN".equals(x.getStatus())) throw PeopleAccess.conflict("This exit is closed.");
        if (b == null) return refresh(x);
        Employee e = core.employee(x.getEmployeeId());
        if (b.getFinalPayAmount() != null) {
            access.requireAdmin(c, "Only HQ can set final pay.");
            if (b.getFinalPayAmount() < 0) throw PeopleAccess.bad("finalPayAmount", "Enter 0 or more");
            x.setFinalPayAmount(b.getFinalPayAmount());
        }
        if (b.getExitInterviewNote() != null) x.setExitInterviewNote(b.getExitInterviewNote());
        if (b.getFinalDay() != null) {
            LocalDate fin = PeopleRules.parseDate(b.getFinalDay());
            if (fin == null || fin.isBefore(PeopleRules.parseDate(x.getNoticeOn()))) throw PeopleAccess.bad("finalDay", "The final day must be on or after the notice date");
            x.setFinalDay(fin.toString());
        }
        core.timeline(e, "Exit details updated", c.name());
        return refresh(mongo.save(x));
    }

    public Exit clearance(String id, PeopleRequests.ClearanceBody b) {
        PeopleAccess.Caller c = access.staff();
        Exit x = exit(c, id);
        if (!"OPEN".equals(x.getStatus())) throw PeopleAccess.conflict("This exit is closed.");
        applyClearance(c, b, x.getClearance(), x.getWaived(), true, x.getFinalPayAmount());
        if (b.getKey().equals("access") && !Boolean.FALSE.equals(b.getDone()) && b.getWaiveReason() == null) return removeAccess(id);
        core.timeline(core.employee(x.getEmployeeId()), "Exit clearance: " + b.getKey().replace('_', ' ')
                + (b.getWaiveReason() != null ? " waived (" + b.getWaiveReason().trim() + ")" : Boolean.FALSE.equals(b.getDone()) ? " undone" : " done"), c.name());
        return refresh(mongo.save(x));
    }

    /** Shared by moves and exits. */
    static void applyClearance(PeopleAccess.Caller c, PeopleRequests.ClearanceBody b, Map<String, Employee.Stamp> done,
                               Map<String, Waiver> waived, boolean exit, Double finalPay) {
        PeopleRules.ClearanceItem item = b == null ? null : PeopleRules.clearanceItem(b.getKey());
        if (item == null || (!exit && item.exitOnly())) throw PeopleAccess.bad("key", "Unknown clearance item");
        if (b.getWaiveReason() != null) {
            if (!c.isAdmin()) throw PeopleAccess.forbidden("Only HQ can waive a clearance item.");
            if (b.getWaiveReason().isBlank()) throw PeopleAccess.bad("waiveReason", "Give the reason for the waiver");
            waived.put(item.key(), new Waiver(b.getWaiveReason().trim(), System.currentTimeMillis(), c.name()));
            return;
        }
        if (item.computed()) throw PeopleAccess.badRequest(item.label() + " is checked from ParcelFlow's records: settle it there.");
        if ("final_pay".equals(item.key()) && !Boolean.FALSE.equals(b.getDone()) && finalPay == null) {
            throw PeopleAccess.badRequest("Set the final pay amount first.");
        }
        if (Boolean.FALSE.equals(b.getDone())) done.remove(item.key());
        else done.put(item.key(), new Employee.Stamp(System.currentTimeMillis(), c.name()));
    }

    /** Required clearance items that are neither done nor waived. */
    static List<String> outstanding(boolean exit, Accountability a, Map<String, Employee.Stamp> done, Map<String, Waiver> waived, boolean accessDone) {
        List<String> out = new ArrayList<>();
        for (PeopleRules.ClearanceItem it : PeopleRules.CLEARANCE_ITEMS) {
            if (it.optional() || (!exit && it.exitOnly())) continue;
            if (!exit && "access".equals(it.key())) continue; // switched when the move completes
            if (waived.containsKey(it.key())) continue;
            boolean ok = it.computed() ? PeopleQueries.clear(it.key(), a) : "access".equals(it.key()) ? accessDone : done.containsKey(it.key());
            if (!ok) out.add(it.label());
        }
        return out;
    }

    public Exit removeAccess(String id) {
        PeopleAccess.Caller c = access.staff();
        Exit x = exit(c, id);
        Employee e = core.employee(x.getEmployeeId());
        core.setAccess(e, false);
        core.save(e);
        long now = System.currentTimeMillis();
        x.setAccessRemovedAt(now);
        x.getClearance().put("access", new Employee.Stamp(now, c.name()));
        core.timeline(e, "ParcelFlow access removed", c.name());
        return refresh(mongo.save(x));
    }

    public Exit close(String id) {
        PeopleAccess.Caller c = access.staff();
        Exit x = exit(c, id);
        if (!"OPEN".equals(x.getStatus())) throw PeopleAccess.conflict("This exit is already closed.");
        Employee e = core.employee(x.getEmployeeId());
        LocalDate fin = PeopleRules.parseDate(x.getFinalDay());
        if (!PeopleRules.today().isAfter(fin)) throw PeopleAccess.badRequest("The exit can be closed only after the final day (" + x.getFinalDay() + ").");
        if (PeopleRules.DEVELOPMENTAL_TYPES.contains(e.getEmploymentType()) && e.getEndAssessment() == null) {
            throw PeopleAccess.badRequest("Record the end-of-assignment assessment first");
        }
        Accountability a = queries.accountability(e);
        List<String> missing = outstanding(true, a, x.getClearance(), x.getWaived(), x.getAccessRemovedAt() != null);
        if (!missing.isEmpty()) {
            String held = PeopleQueries.describe(a);
            throw PeopleAccess.badRequest("Still outstanding: " + String.join("; ", missing) + "."
                    + (held.isEmpty() ? "" : " " + e.getName() + " still has " + held + ".")
                    + " Separation does not cancel unresolved accountability.");
        }
        long now = System.currentTimeMillis();
        x.setAccountability(a);
        x.setStatus("CLOSED");
        x.setClosedAt(now);
        x.setClosedByName(c.name());
        mongo.save(x);
        if (e.isAccessActive()) core.setAccess(e, false);
        e.setStatus("SEPARATED");
        core.save(e);
        core.timeline(e, "Exit closed; separated", c.name());
        return x;
    }

    /** Nightly: at the end of the final day, switch the login off. */
    public int removeAccessAfterFinalDay() {
        String today = PeopleRules.today().toString();
        int n = 0;
        for (Exit x : mongo.find(new Query(Criteria.where("status").is("OPEN").and("accessRemovedAt").is(null).and("finalDay").lt(today)), Exit.class)) {
            Employee e = core.employee(x.getEmployeeId());
            if (e == null) continue;
            core.setAccess(e, false);
            core.save(e);
            long now = System.currentTimeMillis();
            mongo.updateFirst(new Query(Criteria.where("_id").is(x.getId())), new Update().set("accessRemovedAt", now)
                    .set("clearance.access", new Employee.Stamp(now, "System")), Exit.class);
            core.timeline(e, "ParcelFlow access removed automatically after the final day", "System");
            n++;
        }
        return n;
    }
}
