package shortly.mandmcorp.dev.shortly.service.people;

import java.time.Year;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;

/** Part I: performance plans, disciplinary cases and grievances (HR-017, HR-018, HR-024). */
@Service
@RequiredArgsConstructor
public class CaseService {

    public static final Set<String> OUTCOMES = Set.of("NO_CASE", "VERBAL_WARNING", "WRITTEN_WARNING", "FINAL_WARNING", "SUSPENSION", "DISMISSAL");
    private static final long DAY = 86_400_000L;

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final EmployeeService employees;
    private final RetaliationService retaliation;
    private final ExitService exits;

    public List<HrCase> list(String kind, String status, String officeId) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!c.isAdmin()) cr.and("routedTo").ne("HQ");
        if (kind != null && !kind.isBlank()) cr.and("kind").is(kind);
        if (status != null && !status.isBlank()) cr.and("status").is(status);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "openedAt")), HrCase.class);
    }

    public HrCase get(String id) {
        return hrCase(access.staff(), id);
    }

    private HrCase hrCase(PeopleAccess.Caller c, String id) {
        HrCase hc = mongo.findById(id, HrCase.class);
        if (hc == null || !Objects.equals(hc.getCompanyId(), c.companyId()) || (c.isManager() && !Objects.equals(hc.getOfficeId(), c.officeId()))) {
            throw PeopleAccess.notFound("Case not found");
        }
        if (c.isManager() && "HQ".equals(hc.getRoutedTo())) throw PeopleAccess.forbidden("This case is handled by HQ.");
        return hc;
    }

    private String ref(String kind, String companyId) {
        String prefix = switch (kind) { case "PIP" -> "PIP"; case "DISCIPLINARY" -> "DIS"; default -> "GRV"; };
        int year = Year.now(PeopleRules.ZONE).getValue();
        return String.format("%s-%d-%03d", prefix, year, Long.parseLong(core.nextSeq("case_" + prefix + "_" + year, companyId)));
    }

    public HrCase open(PeopleRequests.CaseBody b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || !Set.of("PIP", "DISCIPLINARY", "GRIEVANCE").contains(b.getKind())) throw PeopleAccess.bad("kind", "Choose the kind of case");
        if (PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        long now = System.currentTimeMillis();
        HrCase.HrCaseBuilder hc = HrCase.builder().companyId(c.companyId()).kind(b.getKind()).employeeId(e.getId()).employeeName(e.getName())
                .officeId(e.getOfficeId()).openedAt(now).openedByName(c.name()).summary(b.getSummary()).category(b.getCategory());
        switch (b.getKind()) {
            case "PIP" -> {
                PeopleAccess.checkFields(PeopleRules.pipProblems(b.getSummary(), b.getStandard(), b.getSupport(), b.getCheckpoints()));
                hc.status("OPEN").standard(b.getStandard()).support(b.getSupport()).checkpoints(new ArrayList<>(b.getCheckpoints())).extensions(0);
            }
            case "DISCIPLINARY" -> {
                java.util.Map<String, String> p = new java.util.LinkedHashMap<>();
                if (PeopleRules.blank(b.getAllegation())) p.put("allegation", "State the allegation");
                if (PeopleRules.blank(b.getFacts()) && PeopleRules.blank(b.getSummary())) p.put("facts", "Set out the facts");
                PeopleAccess.checkFields(p);
                if ("SUSPENDED_WITH_PAY".equals(b.getInterimAction())) access.requireAdmin(c, "Only HQ can suspend.");
                hc.status("AWAITING_RESPONSE").allegation(b.getAllegation()).facts(b.getFacts() != null ? b.getFacts() : b.getSummary())
                        .interimAction(b.getInterimAction());
            }
            default -> {
                if (PeopleRules.blank(b.getSummary())) throw PeopleAccess.bad("summary", "Describe the concern");
                hc.status("OPEN").confidential(Boolean.TRUE.equals(b.getConfidential())).routedTo(PeopleRules.routeGrievance(b.getCategory(), b.getConfidential()));
            }
        }
        HrCase saved = hc.ref(ref(b.getKind(), c.companyId())).build();
        saved = mongo.insert(saved);
        core.timeline(e, saved.getRef() + " opened (" + b.getKind().toLowerCase() + ")", c.name());
        if ("DISCIPLINARY".equals(b.getKind())) {
            if ("SUSPENDED_WITH_PAY".equals(b.getInterimAction())) {
                e.setPreviousStatus(e.getStatus());
                e.setStatus("SUSPENDED");
                core.save(e);
                core.timeline(e, "Suspended with pay pending " + saved.getRef(), c.name());
            }
            core.notifyEmployee(e, "Disciplinary case " + saved.getRef(), "Allegation: " + b.getAllegation() + ". Give your side in My HR before anything is decided.", "/rider/profile");
            retaliation.check(e, "DISCIPLINARY", "Disciplinary case " + saved.getRef() + " opened", c.name());
        } else if ("PIP".equals(b.getKind())) {
            retaliation.check(e, "PIP", "Performance plan " + saved.getRef() + " opened", c.name());
        } else if ("HQ".equals(saved.getRoutedTo())) {
            core.notifyHq(c.companyId(), "Grievance " + saved.getRef() + " for HQ from " + e.getOfficeName() + ".");
        }
        return saved;
    }

    /** The employee raises a grievance (same routing). */
    public HrCase concern(PeopleRequests.ConcernBody b) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        if (e == null) throw PeopleAccess.notFound("No staff file for this account");
        if (b == null || PeopleRules.blank(b.getSummary())) throw PeopleAccess.bad("summary", "Describe your concern");
        if (PeopleRules.blank(b.getCategory())) throw PeopleAccess.bad("category", "Choose a category");
        String routed = PeopleRules.routeGrievance(b.getCategory(), b.getConfidential());
        HrCase hc = mongo.insert(HrCase.builder().companyId(e.getCompanyId()).ref(ref("GRIEVANCE", e.getCompanyId())).kind("GRIEVANCE")
                .employeeId(e.getId()).employeeName(e.getName()).officeId(e.getOfficeId()).status("OPEN").openedAt(System.currentTimeMillis())
                .openedByName(e.getName()).summary(b.getSummary().trim()).category(b.getCategory().toUpperCase())
                .confidential(Boolean.TRUE.equals(b.getConfidential())).routedTo(routed).build());
        if ("HQ".equals(routed)) core.notifyHq(e.getCompanyId(), "A concern (" + hc.getRef() + ") has been raised for HQ. Open it in the HR Dashboard.");
        else core.notifyManagers(e.getOfficeId(), e.getName() + " raised a concern (" + hc.getRef() + "). Open it in the HR Dashboard.");
        return hc;
    }

    public HrCase note(String id, PeopleRequests.NoteBody b) {
        PeopleAccess.Caller c = access.staff();
        HrCase hc = hrCase(c, id);
        if ("CLOSED".equals(hc.getStatus())) throw PeopleAccess.conflict("Notes can't be added to a closed case.");
        if (b == null || PeopleRules.blank(b.getText())) throw PeopleAccess.bad("text", "Write the note");
        String kind = "EVIDENCE".equals(b.getKind()) ? "EVIDENCE" : "NOTE";
        hc.getNotes().add(HrCase.Note.builder().at(System.currentTimeMillis()).byName(c.name()).text(b.getText().trim()).kind(kind).url(b.getUrl()).build());
        return mongo.save(hc);
    }

    public HrCase response(String id, PeopleRequests.ResponseBody b) {
        PeopleAccess.Caller c = access.staff();
        return recordResponse(hrCase(c, id), b, c.name());
    }

    public HrCase meResponse(String id, PeopleRequests.ResponseBody b) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        HrCase hc = mongo.findById(id, HrCase.class);
        if (hc == null || e == null || !e.getId().equals(hc.getEmployeeId())) throw PeopleAccess.notFound("Case not found");
        return recordResponse(hc, b, e.getName());
    }

    private HrCase recordResponse(HrCase hc, PeopleRequests.ResponseBody b, String byName) {
        if (Set.of("DECIDED", "APPEAL", "CLOSED").contains(hc.getStatus())) throw PeopleAccess.conflict("This case has already been decided.");
        if (b == null || PeopleRules.blank(b.getResponse())) throw PeopleAccess.bad("response", "Write the response");
        hc.setEmployeeResponse(b.getResponse().trim());
        hc.setRespondedAt(System.currentTimeMillis());
        hc.setStatus("UNDER_REVIEW");
        core.timeline(core.employee(hc.getEmployeeId()), "Response recorded on " + hc.getRef(), byName);
        return mongo.save(hc);
    }

    public HrCase checkpoint(String id, int index, PeopleRequests.CheckpointResult b) {
        PeopleAccess.Caller c = access.staff();
        HrCase hc = hrCase(c, id);
        if (!"PIP".equals(hc.getKind()) || "CLOSED".equals(hc.getStatus())) throw PeopleAccess.conflict("Checkpoints are recorded on an open performance plan.");
        if (hc.getCheckpoints() == null || index < 0 || index >= hc.getCheckpoints().size()) throw PeopleAccess.notFound("Checkpoint not found");
        if (b == null || !Set.of("MET", "PARTLY", "NOT_MET").contains(b.getResult())) throw PeopleAccess.bad("result", "Choose met, partly or not met");
        hc.getCheckpoints().get(index).setResult(b.getResult());
        hc.getCheckpoints().get(index).setNote(b.getNote());
        core.timeline(core.employee(hc.getEmployeeId()), hc.getRef() + " checkpoint " + (index + 1) + ": " + b.getResult().toLowerCase(), c.name());
        return mongo.save(hc);
    }

    public HrCase decide(String id, PeopleRequests.CaseDecision b) {
        PeopleAccess.Caller c = access.staff();
        HrCase hc = hrCase(c, id);
        if (Set.of("DECIDED", "APPEAL", "CLOSED").contains(hc.getStatus())) throw PeopleAccess.conflict("This case has already been decided.");
        if (b == null) throw PeopleAccess.badRequest("Send the decision.");
        Employee e = core.employee(hc.getEmployeeId());
        long now = System.currentTimeMillis();
        switch (hc.getKind()) {
            case "DISCIPLINARY" -> {
                if (b.getOutcome() != null && !OUTCOMES.contains(b.getOutcome())) throw PeopleAccess.bad("outcome", "Unknown outcome");
                PeopleAccess.check(PeopleRules.disciplinaryDecisionProblems(hc, b.getDecision(), b.getOutcome(), b.getResponseWaived(), c.isAdmin()));
                hc.setDecision(b.getDecision().trim());
                hc.setOutcome(b.getOutcome());
                hc.setResponseWaived(b.getResponseWaived());
                hc.setDecidedAt(now);
                hc.setDecidedByName(c.name());
                hc.setAppealBy(now + (b.getAppealDays() == null ? 7 : Math.max(0, b.getAppealDays())) * DAY);
                hc.setStatus("DECIDED");
                mongo.save(hc);
                core.timeline(e, hc.getRef() + " decided: " + b.getOutcome().toLowerCase().replace('_', ' '), c.name());
                if ("SUSPENSION".equals(b.getOutcome())) {
                    if (!"SUSPENDED".equals(e.getStatus())) e.setPreviousStatus(e.getStatus());
                    e.setStatus("SUSPENDED");
                    core.save(e);
                } else if ("DISMISSAL".equals(b.getOutcome())) {
                    String today = PeopleRules.today().toString();
                    exits.open(c, e, "DISMISSAL", today, today, "Dismissed: " + hc.getRef(), null, false);
                } else if ("SUSPENDED".equals(e.getStatus()) && "SUSPENDED_WITH_PAY".equals(hc.getInterimAction())) {
                    e.setStatus(e.getPreviousStatus() == null ? "CONFIRMED" : e.getPreviousStatus());
                    core.save(e);
                }
                core.notifyEmployee(e, "Decision on " + hc.getRef(), b.getOutcome().toLowerCase().replace('_', ' ') + ". You can appeal within "
                        + (b.getAppealDays() == null ? 7 : b.getAppealDays()) + " days.", "/rider/profile");
            }
            case "PIP" -> {
                String outcome = b.getPipOutcome() == null ? "MET" : b.getPipOutcome();
                String note = b.getDecision();
                PeopleAccess.check(PeopleRules.pipCloseProblems(hc, outcome, note, b.getNewCheckpoint(), PeopleRules.today()));
                if ("EXTENDED".equals(outcome)) {
                    hc.getCheckpoints().add(HrCase.Checkpoint.builder().dueOn(b.getNewCheckpoint().getDueOn()).target(b.getNewCheckpoint().getTarget()).build());
                    hc.setExtensions((hc.getExtensions() == null ? 0 : hc.getExtensions()) + 1);
                    hc.getNotes().add(HrCase.Note.builder().at(now).byName(c.name()).text("Extended: " + note.trim()).kind("NOTE").build());
                    core.timeline(e, hc.getRef() + " extended to " + b.getNewCheckpoint().getDueOn(), c.name());
                } else {
                    hc.setPipOutcome(outcome);
                    hc.setDecision(note.trim());
                    hc.setDecidedAt(now);
                    hc.setDecidedByName(c.name());
                    hc.setStatus("CLOSED");
                    hc.setClosedAt(now);
                    core.timeline(e, hc.getRef() + " closed: " + outcome.toLowerCase(), c.name());
                }
                mongo.save(hc);
            }
            default -> {
                if ("HQ".equals(hc.getRoutedTo())) access.requireAdmin(c, "Only HQ can decide this grievance.");
                if (PeopleRules.blank(b.getDecision())) throw PeopleAccess.bad("decision", "Record the decision");
                hc.setDecision(b.getDecision().trim());
                hc.setDecidedAt(now);
                hc.setDecidedByName(c.name());
                hc.setStatus("CLOSED");
                hc.setClosedAt(now);
                mongo.save(hc);
                core.timeline(e, hc.getRef() + " decided and closed", c.name());
                core.notifyEmployee(e, "Your concern " + hc.getRef(), "A decision has been made. See My HR.", "/rider/profile");
            }
        }
        return hc;
    }

    public HrCase status(String id, PeopleRequests.CaseStatus b) {
        PeopleAccess.Caller c = access.staff();
        HrCase hc = hrCase(c, id);
        if (b == null || (!"APPEAL".equals(b.getStatus()) && !"CLOSED".equals(b.getStatus()))) throw PeopleAccess.bad("status", "Choose appeal or closed");
        if ("CLOSED".equals(hc.getStatus())) throw PeopleAccess.conflict("This case is already closed.");
        long now = System.currentTimeMillis();
        if ("APPEAL".equals(b.getStatus())) {
            if (!"DECIDED".equals(hc.getStatus())) throw PeopleAccess.conflict("Only a decided case can go to appeal.");
            if (PeopleRules.blank(b.getNote())) throw PeopleAccess.bad("note", "Record the grounds of appeal");
        } else {
            if ("DISCIPLINARY".equals(hc.getKind()) && hc.getDecidedAt() == null) throw PeopleAccess.badRequest("A disciplinary case closes only after a decision.");
            if (hc.getAppealBy() != null && now < hc.getAppealBy() && PeopleRules.blank(b.getNote())) {
                throw PeopleAccess.bad("note", "The appeal period is still open: note that the employee won't appeal");
            }
            hc.setClosedAt(now);
        }
        hc.setStatus(b.getStatus());
        if (!PeopleRules.blank(b.getNote())) hc.getNotes().add(HrCase.Note.builder().at(now).byName(c.name()).text(b.getNote().trim()).kind("NOTE").build());
        core.timeline(core.employee(hc.getEmployeeId()), hc.getRef() + " " + b.getStatus().toLowerCase(), c.name());
        return mongo.save(hc);
    }

    /** The employee's own disciplinary and PIP cases, without internal notes, plus their concerns. */
    public List<HrCase> mine(String employeeId) {
        List<HrCase> out = mongo.find(new Query(Criteria.where("employeeId").is(employeeId)).with(Sort.by(Sort.Direction.DESC, "openedAt")), HrCase.class);
        for (HrCase hc : out) {
            if (hc.getNotes() != null) hc.setNotes(hc.getNotes().stream().filter(n -> !"NOTE".equals(n.getKind())).toList());
        }
        return out;
    }
}
