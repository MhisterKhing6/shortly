package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Probation;

/** Part E (with round-2 targets): probation check-ins and the decision. */
@Service
@RequiredArgsConstructor
public class ProbationService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final EmployeeService employees;
    private final RetaliationService retaliation;
    private final ExitService exits;

    public List<Probation> list(String officeId) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        return mongo.find(new Query(cr), Probation.class);
    }

    private Probation probation(Employee e) {
        Probation p = core.probation(e.getId());
        if (p == null) throw PeopleAccess.badRequest(e.getName() + " has no probation record.");
        return p;
    }

    public Probation targets(String id, PeopleRequests.TargetsBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employees.visible(c, id);
        PeopleAccess.requireWritable(e);
        Probation p = probation(e);
        Map<String, String> errors = new java.util.LinkedHashMap<>();
        if (b == null || PeopleRules.blank(b.getPhase1Targets())) errors.put("phase1Targets", "Set the Phase 1 targets (weeks 1–4: learning and sign-off)");
        if (b == null || PeopleRules.blank(b.getPhase2Targets())) errors.put("phase2Targets", "Set the Phase 2 targets (months 2–3: independent work)");
        PeopleAccess.checkFields(errors);
        p.setPhase1Targets(b.getPhase1Targets().trim());
        p.setPhase2Targets(b.getPhase2Targets().trim());
        p.setTargetsUpdatedAt(System.currentTimeMillis());
        p.setTargetsByName(c.name());
        core.timeline(e, "Probation targets set", c.name());
        return mongo.save(p);
    }

    public Probation checkIn(String id, PeopleRequests.CheckInBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employees.visible(c, id);
        PeopleAccess.requireWritable(e);
        Probation p = probation(e);
        if (p.getDecision() != null && !"EXTEND".equals(p.getDecision())) throw PeopleAccess.conflict("Probation has already been decided.");
        PeopleAccess.checkFields(PeopleRules.checkInProblems(b == null ? null : b.getKey(), b == null ? null : b.getRatings(), b == null ? null : b.getNotes()));
        String targetProblem = PeopleRules.probationTargetProblem(p, b.getKey());
        if (targetProblem != null) throw PeopleAccess.badRequest(targetProblem);
        p.getCheckIns().removeIf(x -> b.getKey().equals(x.getKey()));
        p.getCheckIns().add(Probation.CheckIn.builder().key(b.getKey()).at(System.currentTimeMillis()).ratings(b.getRatings())
                .notes(b.getNotes().trim()).byName(c.name()).build());
        core.timeline(e, "Probation check-in " + b.getKey() + " recorded" + (b.getRatings().containsValue("CONCERN") ? " (concern raised)" : ""), c.name());
        return mongo.save(p);
    }

    public Probation decide(String id, PeopleRequests.ProbationDecisionBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employees.visible(c, id);
        PeopleAccess.requireWritable(e);
        Probation p = probation(e);
        String decision = b == null ? null : b.getDecision();
        if ("SEPARATE".equals(decision)) access.requireAdmin(c, "Only HQ can decide to separate at probation.");
        PeopleAccess.check(PeopleRules.probationDecisionProblems(p, decision, b == null ? null : b.getNote(), b == null ? null : b.getExtendedTo(), c.isAdmin()));
        p.setDecision(decision);
        p.setDecisionNote(b.getNote().trim());
        p.setDecidedAt(System.currentTimeMillis());
        p.setDecidedByName(c.name());
        switch (decision) {
            case "CONFIRM" -> e.setStatus("CONFIRMED");
            case "EXTEND" -> {
                p.setExtendedTo(b.getExtendedTo());
                p.getCheckIns().removeIf(x -> "m3".equals(x.getKey()));
            }
            case "REDEPLOY" -> { /* a move follows; status stays PROBATION */ }
            case "SEPARATE" -> { }
            default -> { }
        }
        mongo.save(p);
        core.save(e);
        core.timeline(e, "Probation decision: " + decision.toLowerCase() + " – " + b.getNote().trim(), c.name());
        if ("EXTEND".equals(decision) || "SEPARATE".equals(decision)) {
            retaliation.check(e, "PROBATION", "Probation decision: " + decision, c.name());
        }
        if ("SEPARATE".equals(decision)) {
            LocalDate today = PeopleRules.today();
            exits.open(c, e, "TERMINATION", today.toString(), today.plusDays(7).toString(), "Separated at probation: " + b.getNote().trim(), null, false);
        }
        return p;
    }
}
