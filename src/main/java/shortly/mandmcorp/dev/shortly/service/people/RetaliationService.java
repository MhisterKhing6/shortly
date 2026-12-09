package shortly.mandmcorp.dev.shortly.service.people;

import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.RetaliationWatch;

/** Round 2 (HR-024 step 7): actions against someone who raised a grievance in the last year go to HQ for a fairness check. */
@Service
@RequiredArgsConstructor
public class RetaliationService {

    private final PeopleCore core;
    private final PeopleAccess access;

    /** Flags the action if the employee raised a grievance in the last 365 days. Never blocks; the actor isn't told. */
    public void check(Employee e, String action, String detail, String byName) {
        if (e == null) return;
        long now = System.currentTimeMillis();
        List<HrCase> grievances = core.mongo().find(new Query(Criteria.where("employeeId").is(e.getId()).and("kind").is("GRIEVANCE")), HrCase.class);
        HrCase g = PeopleRules.recentGrievance(grievances, e.getId(), now);
        if (g == null) return;
        core.mongo().insert(RetaliationWatch.builder().companyId(e.getCompanyId()).employeeId(e.getId()).employeeName(e.getName())
                .officeId(e.getOfficeId()).action(action).detail(detail).byName(byName).at(now)
                .grievanceRef(g.getRef()).grievanceAt(g.getOpenedAt()).status("OPEN").build());
        core.timeline(e, "Sent to HQ for a fairness check", "System");
        core.notifyHq(e.getCompanyId(), "Fairness check: " + action.toLowerCase().replace('_', ' ') + " for " + e.getName()
                + " (" + e.getOfficeName() + "), who raised grievance " + g.getRef() + ". Review it under Cases → Fairness checks.");
    }

    public List<RetaliationWatch> list(String officeId, String status) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Fairness checks are for HQ only.");
        Criteria cr = PeopleAccess.company(c);
        if (officeId != null && !officeId.isBlank()) cr.and("officeId").is(officeId);
        if (status != null && !status.isBlank()) cr.and("status").is(status.toUpperCase());
        return core.mongo().find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "at")), RetaliationWatch.class);
    }

    public RetaliationWatch review(String id, PeopleRequests.WatchReview b) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Fairness checks are for HQ only.");
        RetaliationWatch w = core.mongo().findById(id, RetaliationWatch.class);
        if (w == null || !java.util.Objects.equals(w.getCompanyId(), c.companyId())) throw PeopleAccess.notFound("Fairness check not found");
        if (b == null || !"CLEARED".equals(b.getStatus()) && !"CONCERN".equals(b.getStatus())) throw PeopleAccess.bad("status", "Choose cleared or concern");
        if (PeopleRules.blank(b.getNote())) throw PeopleAccess.bad("note", "Add a note on what you found");
        w.setStatus(b.getStatus());
        w.setReviewNote(b.getNote().trim());
        w.setReviewedByName(c.name());
        w.setReviewedAt(System.currentTimeMillis());
        return core.mongo().save(w);
    }

    public long openCount(String companyId, String officeId) {
        Criteria cr = Criteria.where("companyId").is(companyId).and("status").is("OPEN");
        if (officeId != null) cr.and("officeId").is(officeId);
        return core.mongo().count(new Query(cr), RetaliationWatch.class);
    }
}
