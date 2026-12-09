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
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.LeaveRequest;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;

/** Part G: leave requests, decisions, balance. */
@Service
@RequiredArgsConstructor
public class LeaveService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final PeopleQueries queries;
    private final EmployeeService employees;

    public List<LeaveRequest> list(String status, String officeId, String from, String to) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (status != null && !status.isBlank()) cr.and("status").is(status);
        if (PeopleRules.parseDate(to) != null) cr.and("from").lte(to);
        if (PeopleRules.parseDate(from) != null) cr.and("to").gte(from);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "from")), LeaveRequest.class);
    }

    /** Manager/HQ records leave: created APPROVED. */
    public LeaveRequest record(PeopleRequests.LeaveBody b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        if (c.isManager() && Objects.equals(e.getUserId(), c.id())) throw PeopleAccess.forbidden("You can't approve your own leave; HQ records it.");
        LeaveRequest l = build(c, e, b, "APPROVED", Boolean.TRUE.equals(b.getRetroactive()));
        l.setDecidedByName(c.name());
        l.setDecidedAt(System.currentTimeMillis());
        l = mongo.insert(l);
        core.timeline(e, "Leave recorded: " + describe(l), c.name());
        core.notifyEmployee(e, "Leave recorded", describe(l), "/rider/profile");
        return l;
    }

    /** Staff request: created PENDING; the manager is told. */
    public LeaveRequest request(PeopleRequests.LeaveBody b) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        if (e == null) throw PeopleAccess.notFound("No staff file for this account");
        if (b == null) throw PeopleAccess.badRequest("Send the leave details.");
        LeaveRequest l = mongo.insert(build(c, e, b, "PENDING", false));
        core.timeline(e, "Leave requested: " + describe(l), e.getName());
        core.notifyManagers(e.getOfficeId(), e.getName() + " has requested " + describe(l) + ". Approve or decline it in the HR Dashboard.");
        return l;
    }

    private LeaveRequest build(PeopleAccess.Caller c, Employee e, PeopleRequests.LeaveBody b, String status, boolean retroactive) {
        PeopleAccess.requireWritable(e);
        PeopleSettings s = core.settings(e.getCompanyId());
        LocalDate from = PeopleRules.parseDate(b.getFrom()), to = PeopleRules.parseDate(b.getTo());
        int days = from == null || to == null || to.isBefore(from) ? 0
                : PeopleRules.workingDays(from, to, Boolean.TRUE.equals(s.getWorkSaturday()), s.getPublicHolidays());
        double balance = queries.leaveBalance(e, s).balance();
        Map<String, String> p = PeopleRules.leaveProblems(b.getType(), from, to, days, PeopleRules.today(), s.getLeaveNoticeDays(),
                balance, retroactive, b.getReason());
        if (p.isEmpty()) {
            boolean overlap = mongo.exists(new Query(Criteria.where("employeeId").is(e.getId()).and("status").in("PENDING", "APPROVED")
                    .and("from").lte(to.toString()).and("to").gte(from.toString())), LeaveRequest.class);
            if (overlap) p.put("from", "This overlaps leave already requested or approved");
        }
        Employee cover = null;
        if (p.isEmpty() && !PeopleRules.blank(b.getCoverEmployeeId())) {
            cover = core.employee(b.getCoverEmployeeId());
            if (cover == null || !Objects.equals(cover.getCompanyId(), e.getCompanyId())) p.put("coverEmployeeId", "Cover person not found");
            else if (cover.getId().equals(e.getId())) p.put("coverEmployeeId", "Choose someone else to cover");
            else if (mongo.exists(new Query(Criteria.where("employeeId").is(cover.getId()).and("status").in("PENDING", "APPROVED", "TAKEN")
                    .and("from").lte(to.toString()).and("to").gte(from.toString())), LeaveRequest.class)) {
                p.put("coverEmployeeId", cover.getName() + " is on leave at the same time");
            }
        }
        PeopleAccess.checkFields(p);
        return LeaveRequest.builder().companyId(e.getCompanyId()).employeeId(e.getId()).employeeName(e.getName()).officeId(e.getOfficeId())
                .type(b.getType()).from(from.toString()).to(to.toString()).days(days).reason(b.getReason())
                .coverEmployeeId(cover == null ? null : cover.getId()).coverName(cover == null ? null : cover.getName())
                .handoverNote(b.getHandoverNote()).attachmentUrl(b.getAttachmentUrl()).status(status).requestedAt(System.currentTimeMillis())
                .requestedByName(c.name()).retroactive(retroactive ? true : null).build();
    }

    private LeaveRequest leave(PeopleAccess.Caller c, String id) {
        LeaveRequest l = mongo.findById(id, LeaveRequest.class);
        if (l == null || !Objects.equals(l.getCompanyId(), c.companyId()) || (c.isManager() && !Objects.equals(l.getOfficeId(), c.officeId()))) {
            throw PeopleAccess.notFound("Leave request not found");
        }
        return l;
    }

    public LeaveRequest decide(String id, PeopleRequests.DecisionBody b) {
        PeopleAccess.Caller c = access.staff();
        LeaveRequest l = leave(c, id);
        if (!"PENDING".equals(l.getStatus())) throw PeopleAccess.conflict("Only a pending request can be decided.");
        Employee e = core.employee(l.getEmployeeId());
        if (e != null && Objects.equals(e.getUserId(), c.id())) throw PeopleAccess.forbidden("You can't decide your own leave.");
        if (b == null || b.getApprove() == null) throw PeopleAccess.bad("approve", "Approve or decline");
        if (!b.getApprove() && PeopleRules.blank(b.getNote())) throw PeopleAccess.bad("note", "Say why the leave is declined");
        l.setStatus(b.getApprove() ? "APPROVED" : "DECLINED");
        l.setDecidedByName(c.name());
        l.setDecidedAt(System.currentTimeMillis());
        l.setDecisionNote(b.getNote());
        l = mongo.save(l);
        core.timeline(e, "Leave " + (b.getApprove() ? "approved" : "declined") + ": " + describe(l), c.name());
        core.notifyEmployee(e, "Leave " + (b.getApprove() ? "approved" : "declined"), describe(l)
                + (PeopleRules.blank(b.getNote()) ? "" : " – " + b.getNote()), "/rider/profile");
        return l;
    }

    public LeaveRequest cancel(String id, PeopleRequests.ReasonBody b) {
        PeopleAccess.Caller c = access.staff();
        LeaveRequest l = leave(c, id);
        String reason = b == null ? null : (b.getReason() != null ? b.getReason() : b.getNote());
        if (PeopleRules.blank(reason)) throw PeopleAccess.bad("reason", "Give the reason for cancelling");
        return doCancel(l, reason, c.name());
    }

    public LeaveRequest meCancel(String id) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        LeaveRequest l = mongo.findById(id, LeaveRequest.class);
        if (l == null || e == null || !e.getId().equals(l.getEmployeeId())) throw PeopleAccess.notFound("Leave request not found");
        return doCancel(l, "Cancelled by the employee", e.getName());
    }

    private LeaveRequest doCancel(LeaveRequest l, String reason, String byName) {
        if (!"PENDING".equals(l.getStatus()) && !"APPROVED".equals(l.getStatus())) throw PeopleAccess.conflict("This leave is already " + l.getStatus().toLowerCase() + ".");
        if (!PeopleRules.parseDate(l.getFrom()).isAfter(PeopleRules.today())) throw PeopleAccess.badRequest("Leave that has started can't be cancelled.");
        l.setStatus("CANCELLED");
        l.setCancelReason(reason.trim());
        l = mongo.save(l);
        core.timeline(core.employee(l.getEmployeeId()), "Leave cancelled: " + describe(l) + " (" + reason.trim() + ")", byName);
        return l;
    }

    /** Nightly: approved leave whose last day has passed becomes TAKEN. */
    public long markTaken() {
        return mongo.updateMulti(new Query(Criteria.where("status").is("APPROVED").and("to").lt(PeopleRules.today().toString())),
                new Update().set("status", "TAKEN"), LeaveRequest.class).getModifiedCount();
    }

    static String describe(LeaveRequest l) {
        return l.getType().toLowerCase().replace('_', ' ') + " leave " + l.getFrom() + " to " + l.getTo() + " (" + l.getDays() + " day" + (l.getDays() == 1 ? "" : "s") + ")";
    }
}
