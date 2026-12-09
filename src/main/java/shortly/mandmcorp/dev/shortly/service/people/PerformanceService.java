package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderObservation;
import shortly.mandmcorp.dev.shortly.model.people.AttendanceRow;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.KpiPlan;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;
import shortly.mandmcorp.dev.shortly.model.people.Recognition;
import shortly.mandmcorp.dev.shortly.model.people.Review;

/** Part H reviews and recognition, with round-2 KPI agreement and reward risk check. */
@Service
@RequiredArgsConstructor
public class PerformanceService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final EmployeeService employees;
    private final RetaliationService retaliation;

    /** [first day, last day] of "2026-Q4" or "2026-11". */
    static LocalDate[] periodRange(String period) {
        if (period == null) return null;
        try {
            if (period.matches("^\\d{4}-Q[1-4]$")) {
                int y = Integer.parseInt(period.substring(0, 4)), q = period.charAt(6) - '0';
                LocalDate start = LocalDate.of(y, (q - 1) * 3 + 1, 1);
                return new LocalDate[] {start, start.plusMonths(3).minusDays(1)};
            }
            if (period.matches("^\\d{4}-(0[1-9]|1[0-2])$")) {
                YearMonth ym = YearMonth.parse(period);
                return new LocalDate[] {ym.atDay(1), ym.atEndOfMonth()};
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return null;
    }

    static String currentQuarter(LocalDate d) {
        return d.getYear() + "-Q" + ((d.getMonthValue() - 1) / 3 + 1);
    }

    // =================== Reviews ===================

    public List<Review> list(String period, String officeId, String role) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (period != null && !period.isBlank()) cr.and("period").is(period);
        if (role != null && !role.isBlank()) cr.and("role").is(role);
        List<Review> out = mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "period")), Review.class);
        out.forEach(r -> r.setTotal(PeopleRules.total(r)));
        return out;
    }

    public Review start(PeopleRequests.ReviewStart b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        LocalDate[] range = periodRange(b.getPeriod());
        if (range == null) throw PeopleAccess.bad("period", "Use a period like 2026-Q4 or 2026-11");
        if (mongo.exists(new Query(Criteria.where("employeeId").is(e.getId()).and("period").is(b.getPeriod())), Review.class)) {
            throw PeopleAccess.conflict(e.getName() + " already has a review for " + b.getPeriod() + ".");
        }
        PeopleSettings s = core.settings(c.companyId());
        PeopleSettings.Scorecard card = core.scorecard(s, e.getRole());
        if (card == null) throw PeopleAccess.badRequest("There's no scorecard for the " + e.getRole().toLowerCase() + " role.");
        KpiPlan plan = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("period").is(b.getPeriod())), KpiPlan.class);
        String planProblem = PeopleRules.reviewStartProblem(plan != null, b.getNoPlanReason());
        if (planProblem != null) throw PeopleAccess.bad("noPlanReason", planProblem);

        List<Review.Score> scores = new ArrayList<>();
        for (PeopleSettings.Dimension d : card.getDimensions()) {
            Suggestion sg = suggest(e, d, range);
            scores.add(Review.Score.builder().key(d.getKey()).score(sg == null ? null : sg.score).suggested(sg == null ? null : sg.score)
                    .evidence(sg == null ? null : sg.evidence).build());
        }
        Review r = mongo.insert(Review.builder().companyId(c.companyId()).employeeId(e.getId()).employeeName(e.getName()).role(e.getRole())
                .officeId(e.getOfficeId()).period(b.getPeriod()).scorecardVersion(card.getVersion()).scores(scores)
                .integrityFlag(core.openDisciplinary(e.getId()) > 0).status("DRAFT").reviewerName(c.name())
                .createdAt(System.currentTimeMillis()).kpiPlanId(plan == null ? null : plan.getId())
                .noPlanReason(plan == null ? b.getNoPlanReason().trim() : null).build());
        core.timeline(e, "Review started for " + b.getPeriod(), c.name());
        r.setTotal(PeopleRules.total(r));
        return r;
    }

    private record Suggestion(Double score, String evidence) {}

    /** Suggested score from ParcelFlow's own data; null when it can't be measured. */
    private Suggestion suggest(Employee e, PeopleSettings.Dimension d, LocalDate[] range) {
        double w = d.getWeight();
        long from = TrainingService.ms(range[0]), to = TrainingService.ms(range[1].plusDays(1));
        switch (d.getKey()) {
            case "attendance": {
                List<AttendanceRow> rows = mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("date").gte(range[0].toString())
                        .lte(range[1].toString()).and("status").nin("OFF", "ON_LEAVE")), AttendanceRow.class);
                if (rows.isEmpty()) return null;
                long present = rows.stream().filter(r -> List.of("PRESENT", "LATE", "EXCUSED").contains(r.getStatus())).count();
                long onTime = rows.stream().filter(r -> "PRESENT".equals(r.getStatus())).count();
                long late = rows.stream().filter(r -> "LATE".equals(r.getStatus())).count();
                double att = present / (double) rows.size();
                double punct = onTime + late == 0 ? 1 : onTime / (double) (onTime + late);
                return new Suggestion(round((att + punct) / 2 * w), String.format("Attendance %d%%, punctuality %d%% over %d working days",
                        Math.round(att * 100), Math.round(punct * 100), rows.size()));
            }
            default:
        }
        if (!"RIDER".equals(e.getRole()) || e.getUserId() == null) return null;
        String uid = e.getUserId();
        switch (d.getKey()) {
            case "delivery": {
                int assigned = 0, delivered = 0;
                for (DeliveryAssignments a : assignments(uid, "assignedAt", from, to)) {
                    if (a.getParcels() == null) continue;
                    assigned += a.getParcels().size();
                    delivered += (int) a.getParcels().stream().filter(ParcelInfo::isDelivered).count();
                }
                if (assigned == 0) return null;
                return new Suggestion(round(delivered / (double) assigned * w), delivered + " of " + assigned + " parcels delivered");
            }
            case "cash": {
                double collected = 0, short_ = 0;
                for (DeliveryAssignments a : assignments(uid, "reconciledAt", from, to)) {
                    collected += a.getExpectedAmount() == null ? 0 : a.getExpectedAmount();
                    if (a.getVarianceAmount() != null && a.getVarianceAmount() < 0) short_ += -a.getVarianceAmount();
                }
                if (collected <= 0) return null;
                return new Suggestion(round(Math.max(0, 1 - short_ / collected) * w), String.format("GHS %.2f short of GHS %.2f collected", short_, collected));
            }
            case "safety": {
                long accidents = mongo.count(new Query(Criteria.where("riderId").is(uid).and("type").is(FleetEnums.IncidentType.ACCIDENT)
                        .and("at").gte(from).lt(to)), Incident.class);
                long habits = mongo.count(new Query(Criteria.where("riderId").is(uid).and("at").gte(from).lt(to)), RiderObservation.class);
                double f = Math.max(0, Math.min(1, 1 - 0.5 * accidents - 0.2 * habits));
                return new Suggestion(round(f * w), accidents + " accident(s), " + habits + " risky-habit record(s)");
            }
            case "pod": {
                int delivered = 0, evidenced = 0;
                for (DeliveryAssignments a : assignments(uid, "assignedAt", from, to)) {
                    if (a.getParcels() == null) continue;
                    for (ParcelInfo p : a.getParcels()) {
                        if (!p.isDelivered()) continue;
                        delivered++;
                        if (p.getMarkedLatitude() != null || p.getCompletedAt() != null) evidenced++;
                    }
                }
                if (delivered == 0) return null;
                return new Suggestion(round(evidenced / (double) delivered * w), evidenced + " of " + delivered + " deliveries confirmed");
            }
            default:
                return null; // on_time and the rest are scored by the reviewer
        }
    }

    private List<DeliveryAssignments> assignments(String riderId, String field, long from, long to) {
        return mongo.find(new Query(Criteria.where("riderInfo.riderId").is(riderId).and(field).gte(from).lt(to)), DeliveryAssignments.class);
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private Review review(PeopleAccess.Caller c, String id) {
        Review r = mongo.findById(id, Review.class);
        if (r == null || !Objects.equals(r.getCompanyId(), c.companyId()) || (c.isManager() && !Objects.equals(r.getOfficeId(), c.officeId()))) {
            throw PeopleAccess.notFound("Review not found");
        }
        return r;
    }

    public Review update(String id, PeopleRequests.ReviewUpdate b) {
        PeopleAccess.Caller c = access.staff();
        Review r = review(c, id);
        if ("FINAL".equals(r.getStatus())) throw PeopleAccess.conflict("A final review can't change.");
        Employee e = core.employee(r.getEmployeeId());
        PeopleAccess.requireWritable(e);
        if (b == null) return r;
        if (b.getScores() != null) {
            for (Review.Score in : b.getScores()) {
                r.getScores().stream().filter(s -> s.getKey().equals(in.getKey())).findFirst().ifPresent(s -> {
                    s.setScore(in.getScore());
                    s.setEvidence(in.getEvidence());
                });
            }
        }
        if (b.getStrengths() != null) r.setStrengths(b.getStrengths());
        if (b.getGaps() != null) r.setGaps(b.getGaps());
        if (b.getActions() != null) r.setActions(b.getActions());
        if (b.getIntegrityFlag() != null) r.setIntegrityFlag(b.getIntegrityFlag());
        String to = b.getStatus() == null ? r.getStatus() : b.getStatus();
        if (!List.of("DRAFT", "DISCUSSED", "FINAL").contains(to)) throw PeopleAccess.bad("status", "Unknown status");
        if (!to.equals("DRAFT")) {
            PeopleSettings.Scorecard card = core.scorecard(core.settings(c.companyId()), r.getRole(), r.getScorecardVersion());
            PeopleAccess.check(PeopleRules.reviewProblems(card, r.getScores()));
        }
        if ("FINAL".equals(to)) {
            if (r.getDiscussedAt() == null && !"DISCUSSED".equals(r.getStatus())) throw PeopleAccess.badRequest("Discuss the review with the employee before making it final.");
            if (PeopleRules.blank(r.getActions())) throw PeopleAccess.bad("actions", "Agree the actions before making the review final");
        }
        long now = System.currentTimeMillis();
        if ("DISCUSSED".equals(to) && r.getDiscussedAt() == null) r.setDiscussedAt(now);
        if ("FINAL".equals(to)) r.setFinalisedAt(now);
        String from = r.getStatus();
        r.setStatus(to);
        r = mongo.save(r);
        r.setTotal(PeopleRules.total(r));
        if (!to.equals(from)) {
            core.timeline(e, "Review " + r.getPeriod() + " " + to.toLowerCase() + (to.equals("FINAL") ? " (" + PeopleRules.fmt(r.getTotal()) + ")" : ""), c.name());
            if ("FINAL".equals(to) && r.getTotal() < 70) retaliation.check(e, "LOW_REVIEW", "Review " + r.getPeriod() + " finalised at " + PeopleRules.fmt(r.getTotal()), c.name());
        }
        return r;
    }

    public Review comment(String id, PeopleRequests.CommentBody b) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        Review r = mongo.findById(id, Review.class);
        if (r == null || e == null || !e.getId().equals(r.getEmployeeId()) || "DRAFT".equals(r.getStatus())) throw PeopleAccess.notFound("Review not found");
        if (b == null || PeopleRules.blank(b.getComment())) throw PeopleAccess.bad("comment", "Write your comment");
        r.setEmployeeComment(b.getComment().trim());
        core.timeline(e, "Commented on review " + r.getPeriod(), e.getName());
        return mongo.save(r);
    }

    // =================== Recognition ===================

    public List<Recognition> recognitions() {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, null);
        if (office != null) cr.and("officeId").is(office);
        List<Recognition> out = mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "at")), Recognition.class);
        for (Recognition r : out) {
            r.setLaterIssues(laterIssues(core.employee(r.getEmployeeId()), r.getAt()));
            if (!c.isAdmin()) r.setAmount(null);
        }
        return out;
    }

    /** Round 2: what was recorded against the person after the reward. */
    private List<String> laterIssues(Employee e, long since) {
        List<String> out = new ArrayList<>();
        if (e == null) return out;
        for (HrCase hc : mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("kind").is("DISCIPLINARY").and("openedAt").gt(since)), HrCase.class)) {
            out.add("Disciplinary case " + hc.getRef() + " on " + TrainingService.day(hc.getOpenedAt()));
        }
        if (e.getUserId() == null) return out;
        for (Incident i : mongo.find(new Query(Criteria.where("riderId").is(e.getUserId()).and("at").gt(since)), Incident.class)) {
            out.add("Fleet incident " + i.getRef() + " (" + i.getType().name().toLowerCase().replace('_', ' ') + ") on " + TrainingService.day(i.getAt()));
        }
        int unconfirmed = 0;
        for (DeliveryAssignments a : mongo.find(new Query(Criteria.where("riderInfo.riderId").is(e.getUserId()).and("assignedAt").gt(since)), DeliveryAssignments.class)) {
            if (a.getVarianceAmount() != null && a.getVarianceAmount() < 0 && a.getReconciledAt() != null) {
                out.add(String.format("Cash short GHS %.2f on %s", -a.getVarianceAmount(), TrainingService.day(a.getReconciledAt())));
            }
            if (a.getParcels() != null) unconfirmed += (int) a.getParcels().stream().filter(p -> p.isDelivered() && p.getMarkedLatitude() == null && p.getCompletedAt() == null).count();
        }
        if (unconfirmed > 0) out.add(unconfirmed + " delivery(ies) marked done without confirmation");
        return out;
    }

    public Recognition recognise(PeopleRequests.RecognitionBody b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        if (b.getAmount() != null) access.requireAdmin(c, "Only HQ can give a cash reward.");
        if (PeopleRules.blank(b.getTitle())) throw PeopleAccess.bad("title", "Give the recognition a title");
        if (PeopleRules.blank(b.getReason())) throw PeopleAccess.bad("reason", "Say what it's for");
        Review r = b.getReviewId() != null ? mongo.findById(b.getReviewId(), Review.class)
                : mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("status").is("FINAL")).with(Sort.by(Sort.Direction.DESC, "finalisedAt")), Review.class);
        if (r == null || !"FINAL".equals(r.getStatus()) || !e.getId().equals(r.getEmployeeId())) throw PeopleAccess.badRequest("Recognition needs a final review.");
        PeopleSettings s = core.settings(c.companyId());
        PeopleSettings.Scorecard card = core.scorecard(s, r.getRole(), r.getScorecardVersion());
        PeopleAccess.check(PeopleRules.recognitionProblems(PeopleRules.total(r), s.getRecognitionMinScore(), Boolean.TRUE.equals(r.getIntegrityFlag()),
                (int) core.openDisciplinary(e.getId()), card, r.getScores()));
        Recognition rec = mongo.insert(Recognition.builder().companyId(c.companyId()).employeeId(e.getId()).employeeName(e.getName())
                .officeId(e.getOfficeId()).reviewId(r.getId()).title(b.getTitle().trim()).reason(b.getReason().trim()).amount(b.getAmount())
                .month(YearMonth.now(PeopleRules.ZONE).toString()).at(System.currentTimeMillis()).byName(c.name()).build());
        core.timeline(e, "Recognised: " + rec.getTitle(), c.name());
        return rec;
    }

    // =================== KPI plans (round 2) ===================

    public List<KpiPlan> plans(String officeId, String period, String employeeId) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (period != null && !period.isBlank()) cr.and("period").is(period);
        if (employeeId != null && !employeeId.isBlank()) cr.and("employeeId").is(employeeId);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "period")), KpiPlan.class);
    }

    public KpiPlan agree(PeopleRequests.KpiBody b) {
        PeopleAccess.Caller c = access.staff();
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        if (periodRange(b.getPeriod()) == null) throw PeopleAccess.bad("period", "Use a period like 2026-Q4 or 2026-11");
        if (mongo.exists(new Query(Criteria.where("employeeId").is(e.getId()).and("period").is(b.getPeriod())), Review.class)) {
            throw PeopleAccess.badRequest("The review for this period has started; the KPIs can't change now");
        }
        PeopleSettings.Scorecard card = core.scorecard(core.settings(c.companyId()), e.getRole());
        if (card == null) throw PeopleAccess.badRequest("There's no scorecard for the " + e.getRole().toLowerCase() + " role.");
        PeopleAccess.check(PeopleRules.kpiPlanProblems(card, b.getTargets()));
        KpiPlan p = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("period").is(b.getPeriod())), KpiPlan.class);
        boolean isNew = p == null;
        if (isNew) p = KpiPlan.builder().companyId(c.companyId()).employeeId(e.getId()).period(b.getPeriod()).build();
        p.setEmployeeName(e.getName());
        p.setOfficeId(e.getOfficeId());
        p.setRole(e.getRole());
        p.setScorecardVersion(card.getVersion());
        p.setTargets(b.getTargets());
        p.setNote(b.getNote());
        p.setAgreedAt(System.currentTimeMillis());
        p.setAgreedByName(c.name());
        p.setAcknowledgedAt(null);
        p.setEmployeeNote(null);
        p = mongo.save(p);
        core.timeline(e, "KPIs " + (isNew ? "agreed" : "changed") + " for " + b.getPeriod(), c.name());
        core.notifyEmployee(e, "KPIs " + (isNew ? "agreed" : "changed"), "Your KPIs for " + b.getPeriod() + " are ready. Open My HR to acknowledge them.", "/rider/profile");
        return p;
    }

    public KpiPlan acknowledge(String id, PeopleRequests.AckBody b) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        KpiPlan p = mongo.findById(id, KpiPlan.class);
        if (p == null || e == null || !e.getId().equals(p.getEmployeeId())) throw PeopleAccess.notFound("KPI plan not found");
        p.setAcknowledgedAt(System.currentTimeMillis());
        p.setEmployeeNote(b == null ? null : b.getNote());
        core.timeline(e, "Acknowledged KPIs for " + p.getPeriod(), e.getName());
        return mongo.save(p);
    }

    static String nextPeriod(String quarter) {
        int y = Integer.parseInt(quarter.substring(0, 4)), q = quarter.charAt(6) - '0';
        return q == 4 ? (y + 1) + "-Q1" : y + "-Q" + (q + 1);
    }
}
