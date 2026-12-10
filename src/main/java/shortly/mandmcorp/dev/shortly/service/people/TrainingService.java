package shortly.mandmcorp.dev.shortly.service.people;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderObservation;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;
import shortly.mandmcorp.dev.shortly.model.people.Review;
import shortly.mandmcorp.dev.shortly.model.people.TrainingRecord;
import shortly.mandmcorp.dev.shortly.model.people.TrainingSession;

/** Part D: training records, sign-off, sessions; round-2 training needs analysis. */
@Service
@RequiredArgsConstructor
public class TrainingService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final EmployeeService employees;

    public record Matrix(List<Employee> employees, List<TrainingRecord> records) {}

    public Matrix matrix(String officeId, String competency) {
        PeopleAccess.Caller c = access.staff();
        List<Employee> staff = employees.list(officeId, null, null, null, false, false);
        Criteria cr = Criteria.where("employeeId").in(staff.stream().map(Employee::getId).toList());
        if (competency != null && !competency.isBlank()) cr.and("competency").is(competency);
        List<TrainingRecord> records = mongo.find(new Query(cr), TrainingRecord.class);
        LocalDate today = PeopleRules.today();
        records.forEach(r -> r.setState(PeopleRules.trainingState(r, today)));
        return new Matrix(staff, records);
    }

    private TrainingRecord record(Employee e, String competency) {
        TrainingRecord r = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("competency").is(competency)), TrainingRecord.class);
        if (r == null) r = TrainingRecord.builder().companyId(e.getCompanyId()).employeeId(e.getId()).competency(competency).build();
        return r;
    }

    private Employee employeeFor(PeopleAccess.Caller c, String id, String competency) {
        Employee e = employees.visible(c, id);
        PeopleAccess.requireWritable(e);
        PeopleRules.Competency comp = PeopleRules.competency(competency);
        if (comp == null) throw PeopleAccess.notFound("Unknown skill: " + competency);
        if (!comp.roles().contains(e.getRole())) throw PeopleAccess.badRequest("The " + comp.label() + " skill doesn't apply to the " + e.getRole().toLowerCase() + " role.");
        return e;
    }

    public TrainingRecord step(String id, String competency, PeopleRequests.StepBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employeeFor(c, id, competency);
        if (b == null || b.getStep() == null) throw PeopleAccess.bad("step", "Choose the step");
        TrainingRecord r = record(e, competency);
        String problem = PeopleRules.stepProblem(r, b.getStep());
        if (problem != null) throw PeopleAccess.badRequest(problem);
        long at = b.getAt() != null ? b.getAt() : System.currentTimeMillis();
        if (at > System.currentTimeMillis() + 60_000) throw PeopleAccess.bad("at", "The date can't be in the future");
        if (b.getTrainerName() != null) r.setTrainerName(b.getTrainerName());
        int passMark = core.settings(e.getCompanyId()).getTrainingPassMark();
        switch (b.getStep()) {
            case "explained" -> r.setExplainedAt(at);
            case "demonstrated" -> r.setDemonstratedAt(at);
            case "supervised" -> r.setSupervisedPracticeAt(at);
            case "assessed" -> {
                if (b.getScore() == null || b.getScore() < 0 || b.getScore() > 100) throw PeopleAccess.bad("score", "Enter the score from 0 to 100");
                boolean passed = b.getScore() >= passMark;
                if (r.getFirstAttemptPassed() == null) r.setFirstAttemptPassed(passed);
                if (!passed) r.getFailedAt().add(at);
                r.setAssessedAt(at);
                r.setAssessmentScore(b.getScore());
                r.setAssessmentPassed(passed);
                r.setGaps(b.getGaps());
            }
            default -> throw PeopleAccess.bad("step", "Unknown step");
        }
        r = mongo.save(r);
        core.timeline(e, "Training (" + PeopleRules.competency(competency).label() + "): " + b.getStep()
                + ("assessed".equals(b.getStep()) ? " " + b.getScore() + "%" + (Boolean.TRUE.equals(r.getAssessmentPassed()) ? " (passed)" : " (not passed)") : ""), c.name());
        r.setState(PeopleRules.trainingState(r, PeopleRules.today()));
        return r;
    }

    public TrainingRecord authorise(String id, String competency) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employeeFor(c, id, competency);
        TrainingRecord r = record(e, competency);
        PeopleSettings s = core.settings(e.getCompanyId());
        PeopleAccess.check(PeopleRules.signOffProblems(r.getId() == null ? null : r, s.getTrainingPassMark()));
        r.setAuthorizedAt(System.currentTimeMillis());
        r.setAuthorizedByName(c.name());
        r.setRefresherDueOn(PeopleRules.today().plusMonths(s.getRefresherMonths()).toString());
        r = mongo.save(r);
        core.timeline(e, "Signed off: " + PeopleRules.competency(competency).label(), c.name());
        r.setState(PeopleRules.trainingState(r, PeopleRules.today()));
        return r;
    }

    public TrainingRecord revoke(String id, String competency, PeopleRequests.ReasonBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employeeFor(c, id, competency);
        String reason = b == null ? null : (b.getReason() != null ? b.getReason() : b.getNote());
        if (PeopleRules.blank(reason)) throw PeopleAccess.bad("reason", "Give the reason for revoking the sign-off");
        TrainingRecord r = record(e, competency);
        r.setAuthorizedAt(null);
        r.setAuthorizedByName(null);
        r.setRefresherDueOn(null);
        r.setAssessedAt(null);
        r.setAssessmentScore(null);
        r.setAssessmentPassed(null);
        r = mongo.save(r);
        core.timeline(e, "Sign-off revoked (" + PeopleRules.competency(competency).label() + "): " + reason.trim(), c.name());
        r.setState(PeopleRules.trainingState(r, PeopleRules.today()));
        return r;
    }

    // ---- Sessions ----
    public List<TrainingSession> sessions() {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        if (c.isManager()) cr.orOperator(Criteria.where("officeId").is(c.officeId()), Criteria.where("officeId").is(null));
        List<TrainingSession> out = mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "date")), TrainingSession.class);
        out.forEach(this::withAttendees);
        return out;
    }

    /** Attendees with names: everyone invited plus anyone recorded as attending. */
    TrainingSession withAttendees(TrainingSession s) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (s.getEmployeeIds() != null) ids.addAll(s.getEmployeeIds());
        if (s.getAttended() != null) ids.addAll(s.getAttended());
        List<TrainingSession.Attendee> list = new ArrayList<>();
        for (String id : ids) {
            Employee e = core.employee(id);
            list.add(new TrainingSession.Attendee(id, e == null ? null : e.getName(), s.getAttended() != null && s.getAttended().contains(id)));
        }
        s.setAttendees(list);
        return s;
    }

    public TrainingSession createSession(PeopleRequests.SessionBody b) {
        PeopleAccess.Caller c = access.staff();
        Map<String, String> p = new LinkedHashMap<>();
        if (b == null || PeopleRules.blank(b.getTitle())) p.put("title", "Enter the session title");
        if (b == null || PeopleRules.competency(b.getCompetency()) == null) p.put("competency", "Choose the skill");
        if (b == null || PeopleRules.parseDate(b.getDate()) == null) p.put("date", "Choose the date");
        if (b == null || PeopleRules.blank(b.getTrainerName())) p.put("trainerName", "Name the trainer");
        PeopleAccess.checkFields(p);
        String office = c.isManager() ? c.officeId() : b.getOfficeId();
        List<String> ids = b.getEmployeeIds() == null ? List.of() : b.getEmployeeIds();
        for (String eid : ids) employees.visible(c, eid);
        return withAttendees(mongo.insert(TrainingSession.builder().companyId(c.companyId()).title(b.getTitle().trim()).competency(b.getCompetency())
                .date(b.getDate()).trainerName(b.getTrainerName()).officeId(office).employeeIds(ids)
                .createdAt(System.currentTimeMillis()).createdByName(c.name()).build()));
    }

    /** Sets explainedAt (and demonstratedAt) on each attendee. Never signs anyone off. */
    public TrainingSession sessionAttendance(String id, PeopleRequests.SessionAttendanceBody b) {
        PeopleAccess.Caller c = access.staff();
        TrainingSession s = mongo.findById(id, TrainingSession.class);
        PeopleAccess.requireStation(c, s != null, s == null ? null : s.getCompanyId(), "Training session",
                s == null || s.getOfficeId() == null ? c.officeId() : s.getOfficeId());
        List<String> attended = b == null || b.getAttended() == null ? List.of() : b.getAttended();
        long at = LocalDate.parse(s.getDate()).atTime(12, 0).atZone(PeopleRules.ZONE).toInstant().toEpochMilli();
        at = Math.min(at, System.currentTimeMillis());
        for (String eid : attended) {
            Employee e = employees.visible(c, eid);
            PeopleRules.Competency comp = PeopleRules.competency(s.getCompetency());
            if (!comp.roles().contains(e.getRole()) || "ARCHIVED".equals(e.getStatus())) continue;
            TrainingRecord r = record(e, s.getCompetency());
            if (r.getAuthorizedAt() != null) continue;
            if (r.getExplainedAt() == null) r.setExplainedAt(at);
            if (Boolean.TRUE.equals(b.getDemonstrated()) && r.getDemonstratedAt() == null) r.setDemonstratedAt(Math.max(at, r.getExplainedAt()));
            r.setTrainerName(s.getTrainerName());
            mongo.save(r);
            core.timeline(e, "Attended training session: " + s.getTitle(), c.name());
        }
        s.setAttended(attended);
        s.setDemonstrated(b != null && Boolean.TRUE.equals(b.getDemonstrated()));
        s.setAttendanceRecordedAt(System.currentTimeMillis());
        return withAttendees(mongo.save(s));
    }

    // ---- Round 2: training needs ----
    public record Signal(String source, int count, String text) {}
    public record TrainingNeed(String competency, String officeId, String officeName, int needed, int notSignedOff, int refresherDue,
                               int failedAssessments, List<Signal> signals, int plannedSessions, Double firstTimePassRate, int issuesAfterSignOff) {}

    public List<TrainingNeed> needs(String officeId) {
        PeopleAccess.Caller c = access.staff();
        String office = access.officeFilter(c, officeId);
        core.syncUsers(c.companyId());
        Criteria ec = PeopleAccess.company(c).and("status").in(PeopleRules.WORKING_STATUSES);
        if (office != null) ec.and("officeId").is(office);
        List<Employee> staff = mongo.find(new Query(ec), Employee.class);
        Map<String, Map<String, TrainingRecord>> recs = core.training(staff.stream().map(Employee::getId).toList());
        LocalDate today = PeopleRules.today();
        long since = today.minusDays(90).atStartOfDay(PeopleRules.ZONE).toInstant().toEpochMilli();

        // signals per (office, competency): count and the user ids involved
        Map<String, Map<String, int[]>> counts = new HashMap<>();
        Map<String, Map<String, List<String>>> who = new HashMap<>();
        java.util.function.BiConsumer<String[], String> add = (oc, userOrEmp) -> {
            counts.computeIfAbsent(oc[0] + "|" + oc[1], k -> new HashMap<>()).computeIfAbsent(oc[2], k -> new int[1])[0]++;
            who.computeIfAbsent(oc[0] + "|" + oc[1], k -> new HashMap<>()).computeIfAbsent(oc[2], k -> new ArrayList<>()).add(userOrEmp);
        };
        Map<String, Employee> byUser = new HashMap<>();
        staff.forEach(e -> { if (e.getUserId() != null) byUser.put(e.getUserId(), e); });

        // CASH: rider reconciliation shortages
        for (DeliveryAssignments a : mongo.find(new Query(Criteria.where("riderInfo.riderId").in(byUser.keySet()).and("reconciledAt").gte(since)
                .and("varianceAmount").lt(0)), DeliveryAssignments.class)) {
            Employee e = byUser.get(a.getRiderInfo().getRiderId());
            if (e != null) add.accept(new String[] {e.getOfficeId(), "cash_collection", "CASH"}, e.getId());
        }
        // INCIDENTS: accidents, risky-riding observations, failed inspections
        for (Incident i : mongo.find(new Query(Criteria.where("riderId").in(byUser.keySet()).and("at").gte(since)
                .and("type").in(FleetEnums.IncidentType.ACCIDENT, FleetEnums.IncidentType.NEAR_MISS)), Incident.class)) {
            Employee e = byUser.get(i.getRiderId());
            if (e != null) add.accept(new String[] {e.getOfficeId(), "safe_riding", "INCIDENTS"}, e.getId());
        }
        for (RiderObservation o : mongo.find(new Query(Criteria.where("riderId").in(byUser.keySet()).and("at").gte(since)), RiderObservation.class)) {
            Employee e = byUser.get(o.getRiderId());
            if (e != null) add.accept(new String[] {e.getOfficeId(), "safe_riding", "INCIDENTS"}, e.getId());
        }
        for (Inspection i : mongo.find(new Query(Criteria.where("riderId").in(byUser.keySet()).and("at").gte(since)
                .and("disposition").is(FleetEnums.Disposition.DO_NOT_DISPATCH)), Inspection.class)) {
            Employee e = byUser.get(i.getRiderId());
            if (e != null) add.accept(new String[] {e.getOfficeId(), "safe_riding", "INCIDENTS"}, e.getId());
        }
        // AUDIT: delivered parcels with no confirmation evidence (no GPS mark and no completion time)
        for (DeliveryAssignments a : mongo.find(new Query(Criteria.where("riderInfo.riderId").in(byUser.keySet()).and("assignedAt").gte(since)), DeliveryAssignments.class)) {
            Employee e = byUser.get(a.getRiderInfo().getRiderId());
            if (e == null || a.getParcels() == null) continue;
            for (ParcelInfo p : a.getParcels()) {
                if (p.isDelivered() && p.getMarkedLatitude() == null && p.getCompletedAt() == null) add.accept(new String[] {e.getOfficeId(), "pod", "AUDIT"}, e.getId());
            }
        }
        // REVIEWS: dimensions under 60% of weight
        PeopleSettings s = core.settings(c.companyId());
        for (Review r : mongo.find(new Query(Criteria.where("employeeId").in(staff.stream().map(Employee::getId).toList()).and("status").is("FINAL")
                .and("finalisedAt").gte(since)), Review.class)) {
            PeopleSettings.Scorecard card = core.scorecard(s, r.getRole(), r.getScorecardVersion());
            if (card == null || r.getScores() == null) continue;
            for (PeopleSettings.Dimension d : card.getDimensions()) {
                String skill = PeopleRules.DIMENSION_SKILL.get(d.getKey());
                Review.Score sc = r.getScores().stream().filter(x -> d.getKey().equals(x.getKey())).findFirst().orElse(null);
                if (skill != null && sc != null && sc.getScore() != null && sc.getScore() < d.getWeight() * 0.6) add.accept(new String[] {r.getOfficeId(), skill, "REVIEWS"}, r.getEmployeeId());
            }
        }
        // DISCIPLINE: cases whose category points to a skill
        for (HrCase hc : mongo.find(new Query(PeopleAccess.company(c).and("kind").is("DISCIPLINARY").and("openedAt").gte(since)), HrCase.class)) {
            String skill = hc.getCategory() == null ? null : PeopleRules.CATEGORY_SKILL.get(hc.getCategory().toUpperCase());
            if (skill != null && (office == null || office.equals(hc.getOfficeId()))) add.accept(new String[] {hc.getOfficeId(), skill, "DISCIPLINE"}, hc.getEmployeeId());
        }

        Map<String, Employee> byId = new HashMap<>();
        staff.forEach(e -> byId.put(e.getId(), e));
        List<TrainingSession> future = mongo.find(new Query(PeopleAccess.company(c).and("date").gte(today.toString())), TrainingSession.class);
        Map<String, String> officeNames = new HashMap<>();
        List<String> offices = staff.stream().map(Employee::getOfficeId).filter(Objects::nonNull).distinct().toList();
        List<TrainingNeed> out = new ArrayList<>();
        for (String oid : offices) {
            String oname = officeNames.computeIfAbsent(oid, k -> { Office o = core.office(k); return o == null ? null : o.getName(); });
            for (PeopleRules.Competency comp : PeopleRules.COMPETENCIES) {
                List<Employee> needing = staff.stream().filter(e -> oid.equals(e.getOfficeId()) && comp.roles().contains(e.getRole())).toList();
                int notSigned = 0, refresher = 0, failed = 0, assessed = 0, firstPass = 0;
                for (Employee e : needing) {
                    TrainingRecord r = recs.getOrDefault(e.getId(), Map.of()).get(comp.key());
                    String st = PeopleRules.trainingState(r, today);
                    if (!PeopleRules.signedOff(st)) notSigned++;
                    if (PeopleRules.REFRESHER_DUE.equals(st) || PeopleRules.LAPSED.equals(st)) refresher++;
                    if (r != null) {
                        failed += (int) r.getFailedAt().stream().filter(t -> t >= since).count();
                        if (r.getFirstAttemptPassed() != null) { assessed++; if (r.getFirstAttemptPassed()) firstPass++; }
                    }
                }
                // ASSESSMENTS signal from failed practical assessments
                List<Signal> signals = new ArrayList<>();
                Map<String, int[]> sc = counts.getOrDefault(oid + "|" + comp.key(), Map.of());
                int issuesAfter = 0;
                for (Map.Entry<String, int[]> en : sc.entrySet()) {
                    signals.add(new Signal(en.getKey(), en.getValue()[0], signalText(en.getKey(), en.getValue()[0])));
                    for (String eid : who.get(oid + "|" + comp.key()).get(en.getKey())) {
                        TrainingRecord r = recs.getOrDefault(eid, Map.of()).get(comp.key());
                        if (PeopleRules.signedOff(PeopleRules.trainingState(r, today))) issuesAfter++;
                    }
                }
                if (failed > 0) signals.add(new Signal("ASSESSMENTS", failed, failed + " failed practical assessment(s) in 90 days"));
                if (needing.isEmpty() && signals.isEmpty()) continue;
                if (notSigned == 0 && refresher == 0 && failed == 0 && signals.isEmpty()) continue;
                int planned = (int) future.stream().filter(t -> comp.key().equals(t.getCompetency()) && (t.getOfficeId() == null || oid.equals(t.getOfficeId()))).count();
                out.add(new TrainingNeed(comp.key(), oid, oname, needing.size(), notSigned, refresher, failed, signals, planned,
                        assessed == 0 ? null : Math.round(firstPass * 1000.0 / assessed) / 1000.0, issuesAfter));
            }
        }
        return out;
    }

    private static String signalText(String source, int n) {
        return switch (source) {
            case "CASH" -> n + " cash shortage(s) at reconciliation";
            case "INCIDENTS" -> n + " accident, risky-riding or failed-inspection record(s)";
            case "AUDIT" -> n + " delivery(ies) marked done without confirmation evidence";
            case "REVIEWS" -> n + " review score(s) under 60%";
            case "DISCIPLINE" -> n + " disciplinary case(s)";
            case "COMPLAINTS" -> n + " customer complaint(s)";
            default -> n + " signal(s)";
        };
    }

    static long ms(LocalDate d) {
        return d.atStartOfDay(PeopleRules.ZONE).toInstant().toEpochMilli();
    }

    static String day(long ms) {
        return Instant.ofEpochMilli(ms).atZone(PeopleRules.ZONE).toLocalDate().toString();
    }
}
