package shortly.mandmcorp.dev.shortly.service.people;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;
import shortly.mandmcorp.dev.shortly.model.people.Probation;
import shortly.mandmcorp.dev.shortly.model.people.Review;
import shortly.mandmcorp.dev.shortly.model.people.TrainingRecord;

/**
 * Pure HR rules (SOP Volume 9), the backend copy of the frontend's src/utils/peopleRules.ts.
 *
 * NOTE: the constants below (onboarding items, competencies, required documents, probation areas,
 * clearance items, default scorecards, dimension-to-skill map) were written from the backend spec,
 * which names them without listing them. Check them against peopleRules.ts and keep the two in step.
 */
public final class PeopleRules {

    private PeopleRules() {}

    public static final ZoneId ZONE = ZoneId.of("Africa/Accra");
    private static final Pattern HH_MM = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");
    private static final Pattern PHONE = Pattern.compile("^0\\d{9}$");

    // ================= Constants =================

    public static final List<String> ROLES = List.of("RIDER", "FRONTDESK", "MANAGER", "CALLER", "ADMIN");
    public static final List<String> EMPLOYMENT_TYPES = List.of("PERMANENT", "FIXED_TERM", "TEMPORARY", "INTERN", "NATIONAL_SERVICE", "CASUAL");
    public static final Set<String> DEVELOPMENTAL_TYPES = Set.of("TEMPORARY", "INTERN", "NATIONAL_SERVICE");
    public static final Set<String> END_DATE_TYPES = Set.of("FIXED_TERM", "TEMPORARY", "INTERN", "NATIONAL_SERVICE");
    public static final List<String> STATUSES = List.of("PRE_START", "ONBOARDING", "PROBATION", "CONFIRMED", "ACTING", "ON_LEAVE",
            "SUSPENDED", "NOTICE", "EXIT_CLEARANCE", "SEPARATED", "ARCHIVED");
    /** Staff who are on the books and expected at work (attendance, headcount). */
    public static final Set<String> WORKING_STATUSES = Set.of("ONBOARDING", "PROBATION", "CONFIRMED", "ACTING", "ON_LEAVE", "NOTICE");
    public static final Set<String> GONE_STATUSES = Set.of("SEPARATED", "ARCHIVED");

    /** The nine onboarding checklist items (HR-008). */
    public static final List<String> ONBOARDING_ITEMS = List.of(
            "contract", "id_check", "bank_details", "ssnit", "emergency_contact", "policy_ack", "induction", "uniform", "access");

    public record Competency(String key, String label, Set<String> roles, boolean controlled) {}

    /** Skills, the roles that need them, and whether they block independent work (Appendix G). */
    public static final List<Competency> COMPETENCIES = List.of(
            new Competency("cash_collection", "collecting cash/momo and handing it in", Set.of("RIDER"), true),
            new Competency("parcel_custody", "parcel custody and handover", Set.of("RIDER", "FRONTDESK", "MANAGER"), true),
            new Competency("pod", "proof of delivery", Set.of("RIDER"), true),
            new Competency("safe_riding", "daily inspection and safe riding", Set.of("RIDER"), true),
            new Competency("intake", "parcel intake and labelling", Set.of("FRONTDESK", "MANAGER"), true),
            new Competency("counter_cash", "counter cash and cash-up", Set.of("FRONTDESK", "MANAGER"), true),
            new Competency("reconciliation", "rider reconciliation", Set.of("MANAGER"), true),
            new Competency("call_handling", "call handling and follow-up", Set.of("CALLER"), false),
            new Competency("customer_service", "customer service", Set.of("RIDER", "FRONTDESK", "CALLER", "MANAGER"), false),
            new Competency("data_privacy", "data and privacy", Set.of("FRONTDESK", "CALLER", "MANAGER", "ADMIN"), false));

    public static Competency competency(String key) {
        return COMPETENCIES.stream().filter(c -> c.key().equals(key)).findFirst().orElse(null);
    }

    public static List<Competency> competenciesFor(String role) {
        return COMPETENCIES.stream().filter(c -> c.roles().contains(role)).toList();
    }

    public static final List<String> DOC_TYPES = List.of("CONTRACT", "ASSIGNMENT_LETTER", "ID_CARD", "POLICY_ACK", "GUARANTOR",
            "DRIVING_LICENCE", "SSNIT", "BANK_DETAILS", "CV", "CERTIFICATE", "MEDICAL", "WARNING_LETTER", "OTHER");

    /** Documents a complete personnel file needs (Appendix A). */
    public static List<String> requiredFileDocs(String role, String employmentType) {
        List<String> out = new ArrayList<>();
        boolean developmental = DEVELOPMENTAL_TYPES.contains(employmentType) || "CASUAL".equals(employmentType);
        out.add(developmental ? "ASSIGNMENT_LETTER" : "CONTRACT");
        out.add("ID_CARD");
        out.add("POLICY_ACK");
        if (!developmental) out.add("SSNIT");
        if ("RIDER".equals(role)) {
            out.add("DRIVING_LICENCE");
            out.add("GUARANTOR");
        }
        return out;
    }

    public static final List<String> PROBATION_AREAS = List.of(
            "attendance", "punctuality", "conduct", "quality", "safety", "customer", "teamwork");
    public static final List<String> CHECK_IN_KEYS = List.of("w2", "w4", "m2", "m3");

    public record ClearanceItem(String key, String label, boolean computed, boolean exitOnly, boolean optional) {}

    public static final List<ClearanceItem> CLEARANCE_ITEMS = List.of(
            new ClearanceItem("parcels", "Parcels handed back", true, false, false),
            new ClearanceItem("cash", "Cash handed in", true, true, false),
            new ClearanceItem("vehicle", "Vehicle checked in", true, false, false),
            new ClearanceItem("keys", "Keys returned", true, false, false),
            new ClearanceItem("fuel", "Fuel advances settled", true, true, false),
            new ClearanceItem("access", "ParcelFlow access removed or switched", false, false, false),
            new ClearanceItem("uniform", "Uniform returned", false, true, false),
            new ClearanceItem("devices", "Devices returned", false, false, false),
            new ClearanceItem("final_pay", "Final pay agreed", false, true, false),
            new ClearanceItem("exit_interview", "Exit interview", false, true, true));

    public static ClearanceItem clearanceItem(String key) {
        return CLEARANCE_ITEMS.stream().filter(c -> c.key().equals(key)).findFirst().orElse(null);
    }

    public static final Set<String> RISK_DIMENSIONS = Set.of("safety", "cash", "pod", "privacy", "data", "reconciliation");

    /** Scorecard dimension → competency, for training-needs analysis. */
    public static final Map<String, String> DIMENSION_SKILL = Map.ofEntries(
            Map.entry("cash", "cash_collection"), Map.entry("safety", "safe_riding"), Map.entry("pod", "pod"),
            Map.entry("intake", "intake"), Map.entry("counter_cash", "counter_cash"), Map.entry("custody", "parcel_custody"),
            Map.entry("customer", "customer_service"), Map.entry("calls", "call_handling"), Map.entry("data", "data_privacy"),
            Map.entry("privacy", "data_privacy"), Map.entry("reconciliation", "reconciliation"));

    /** Disciplinary category → competency, for training-needs analysis. */
    public static final Map<String, String> CATEGORY_SKILL = Map.of(
            "CASH", "cash_collection", "SAFETY", "safe_riding", "CUSTODY", "parcel_custody", "POD", "pod",
            "CUSTOMER", "customer_service", "DATA", "data_privacy");

    public static List<PeopleSettings.Scorecard> defaultScorecards() {
        return List.of(
                card("MANAGER", false, dim("reconciliation", "Cash and reconciliation", 20, "Variances and cash-ups on time"),
                        dim("delivery", "Station delivery success", 15, "Delivered ÷ assigned for the station"),
                        dim("safety", "Safety and fleet", 15, "Incidents, inspections"),
                        dim("staff", "Staff management", 15, "Training sign-off, probation, attendance of the team"),
                        dim("customer", "Customer service", 15, "Complaints and resolution"),
                        dim("attendance", "Attendance and punctuality", 10, "Clock-ins"),
                        dim("data", "Data and privacy", 10, "Audit findings")),
                card("RIDER", false, dim("delivery", "Delivery success", 25, "Delivered ÷ assigned"),
                        dim("on_time", "On-time delivery", 10, "Delivered on the promised day"),
                        dim("cash", "Cash handling", 20, "1 − shortages ÷ cash collected"),
                        dim("safety", "Safety", 15, "Accidents and risky-habit records"),
                        dim("pod", "Proof of delivery", 10, "Deliveries with a code or photo"),
                        dim("attendance", "Attendance and punctuality", 10, "Clock-ins"),
                        dim("customer", "Customer service", 10, "Complaints and feedback")),
                card("CALLER", false, dim("calls", "Calls completed", 25, "Follow-up calls made"),
                        dim("resolution", "Resolution", 20, "Issues resolved"),
                        dim("customer", "Customer service", 20, "Call quality"),
                        dim("privacy", "Data and privacy", 15, "Audit findings"),
                        dim("attendance", "Attendance and punctuality", 10, "Clock-ins"),
                        dim("conduct", "Conduct", 10, "Supervisor observation")),
                card("FRONTDESK", true, dim("intake", "Intake accuracy", 25, "Errors at intake"),
                        dim("counter_cash", "Counter cash accuracy", 25, "Cash-up variances"),
                        dim("customer", "Customer service", 20, "Complaints"),
                        dim("custody", "Shelf and parcel custody", 15, "Missing or misplaced parcels"),
                        dim("attendance", "Attendance and punctuality", 10, "Clock-ins"),
                        dim("data", "Data and privacy", 5, "Audit findings")));
    }

    private static PeopleSettings.Scorecard card(String role, boolean proposed, PeopleSettings.Dimension... dims) {
        return PeopleSettings.Scorecard.builder().role(role).version(1).approvedAt(null).proposed(proposed)
                .dimensions(new ArrayList<>(List.of(dims))).build();
    }

    private static PeopleSettings.Dimension dim(String key, String label, double weight, String source) {
        return PeopleSettings.Dimension.builder().key(key).label(label).weight(weight).source(source).build();
    }

    // ================= Dates =================

    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    public static boolean isWorkingDay(LocalDate d, boolean workSaturday, Collection<String> holidays) {
        if (d.getDayOfWeek() == DayOfWeek.SUNDAY) return false;
        if (d.getDayOfWeek() == DayOfWeek.SATURDAY && !workSaturday) return false;
        return holidays == null || !holidays.contains(d.toString());
    }

    /** Working days from..to inclusive. */
    public static int workingDays(LocalDate from, LocalDate to, boolean workSaturday, Collection<String> holidays) {
        int n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) if (isWorkingDay(d, workSaturday, holidays)) n++;
        return n;
    }

    public static boolean isHHmm(String s) {
        return s != null && HH_MM.matcher(s).matches();
    }

    public static boolean isPhone(String s) {
        return s != null && PHONE.matcher(s).matches();
    }

    public static LocalDate parseDate(String s) {
        try {
            return s == null ? null : LocalDate.parse(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** PRESENT or LATE: LATE when more than graceMinutes after the shift start. */
    public static String attendanceStatusOf(String date, String shiftStart, Long clockInAt, int graceMinutes) {
        if (clockInAt == null) return "ABSENT";
        LocalTime start = isHHmm(shiftStart) ? LocalTime.parse(shiftStart) : LocalTime.of(7, 30);
        ZonedDateTime limit = LocalDate.parse(date).atTime(start).plusMinutes(graceMinutes).atZone(ZONE);
        return clockInAt > limit.toInstant().toEpochMilli() ? "LATE" : "PRESENT";
    }

    /** Default shift starts per role (client decision 6). */
    public static String defaultShift(String role, String fallback) {
        if ("MANAGER".equals(role)) return "07:00";
        if ("CALLER".equals(role)) return "08:00";
        return fallback == null ? "07:30" : fallback;
    }

    // ================= Training =================

    public static final String SIGNED_OFF = "SIGNED_OFF", REFRESHER_DUE = "REFRESHER_DUE", LAPSED = "LAPSED",
            READY = "READY_TO_SIGN_OFF", RETRAIN = "RETRAIN", IN_TRAINING = "IN_TRAINING", NOT_STARTED = "NOT_STARTED";

    public static String trainingState(TrainingRecord r, LocalDate today) {
        if (r == null) return NOT_STARTED;
        if (r.getAuthorizedAt() != null) {
            LocalDate due = parseDate(r.getRefresherDueOn());
            if (due == null || due.isAfter(today.plusDays(30))) return SIGNED_OFF;
            if (!due.isBefore(today.minusDays(30))) return REFRESHER_DUE;
            return LAPSED;
        }
        if (r.getAssessedAt() != null) return Boolean.TRUE.equals(r.getAssessmentPassed()) ? READY : RETRAIN;
        if (r.getExplainedAt() != null) return IN_TRAINING;
        return NOT_STARTED;
    }

    public static boolean signedOff(String state) {
        return SIGNED_OFF.equals(state) || REFRESHER_DUE.equals(state);
    }

    /** Controlled skills of the role the person isn't signed off for (REFRESHER_DUE counts; LAPSED doesn't). */
    public static List<String> untrainedControlled(String role, Map<String, TrainingRecord> recordsByCompetency, LocalDate today) {
        List<String> out = new ArrayList<>();
        for (Competency c : competenciesFor(role)) {
            if (c.controlled() && !signedOff(trainingState(recordsByCompetency.get(c.key()), today))) out.add(c.key());
        }
        return out;
    }

    public static String trainingGateMessage(String name, List<String> keys) {
        List<String> labels = keys.stream().map(k -> competency(k) == null ? k : competency(k).label()).toList();
        return name + " isn't signed off yet for: " + String.join("; ", labels) + ". Training comes first (SOP HR-010).";
    }

    /** Every step done, in order, and the assessment passed. */
    public static List<String> signOffProblems(TrainingRecord r, int passMark) {
        List<String> p = new ArrayList<>();
        if (r == null || r.getExplainedAt() == null) p.add("The skill hasn't been explained yet");
        if (r == null || r.getDemonstratedAt() == null) p.add("It hasn't been demonstrated yet");
        if (r == null || r.getSupervisedPracticeAt() == null) p.add("Supervised practice isn't recorded");
        if (r == null || r.getAssessedAt() == null) p.add("The assessment isn't recorded");
        else if (r.getAssessmentScore() == null || r.getAssessmentScore() < passMark) p.add("The assessment score is below the pass mark of " + passMark + "%");
        if (r != null && p.isEmpty()) {
            if (r.getDemonstratedAt() < r.getExplainedAt() || r.getSupervisedPracticeAt() < r.getDemonstratedAt()
                    || r.getAssessedAt() < r.getSupervisedPracticeAt()) p.add("The steps weren't done in order");
        }
        return p;
    }

    public static final List<String> TRAINING_STEPS = List.of("explained", "demonstrated", "supervised", "assessed");

    /** Message if this step can't be recorded yet, else null. */
    public static String stepProblem(TrainingRecord r, String step) {
        int i = TRAINING_STEPS.indexOf(step);
        if (i < 0) return "Unknown step: " + step;
        if (r != null && r.getAuthorizedAt() != null) return "Already signed off. Revoke the sign-off first to retrain.";
        if (i >= 1 && (r == null || r.getExplainedAt() == null)) return "Record that the skill was explained first";
        if (i >= 2 && r.getDemonstratedAt() == null) return "Record the demonstration first";
        if (i >= 3 && r.getSupervisedPracticeAt() == null) return "Record supervised practice first";
        return null;
    }

    /** READY when the backup is signed off on every controlled skill of the holder's role; DEVELOPING when partly. */
    public static String backupReadiness(String holderRole, Map<String, TrainingRecord> backupRecords, LocalDate today, boolean hasBackup) {
        if (!hasBackup) return "NONE";
        return untrainedControlled(holderRole, backupRecords, today).isEmpty() ? "READY" : "DEVELOPING";
    }

    // ================= Availability (round 2) =================

    /**
     * Why this person can't be given work today, or null. Always blocks (no override).
     * @param leaveType  type of APPROVED or TAKEN leave covering today, or null
     * @param leaveTo    last day of that leave
     * @param finalDay   final day of an open exit, or null
     */
    public static String availabilityProblem(Employee e, LocalDate today, String leaveType, String leaveTo, String finalDay) {
        if (e == null) return null;
        String n = e.getName();
        String s = e.getStatus();
        if ("SEPARATED".equals(s) || "ARCHIVED".equals(s) || "EXIT_CLEARANCE".equals(s)) return n + " has left M&M and can't be given work.";
        if ("SUSPENDED".equals(s)) return n + " is suspended and can't be given work.";
        if ("PRE_START".equals(s)) return n + " hasn't started yet (start date " + e.getStartDate() + ").";
        LocalDate fd = parseDate(finalDay);
        if (fd != null && today.isAfter(fd)) return n + "'s final day was " + finalDay + ". Close the exit instead.";
        if (leaveType != null) return n + " is on " + leaveType.toLowerCase().replace('_', ' ') + " leave until " + leaveTo
                + ". Choose someone else, or cancel the leave first.";
        if ("ON_LEAVE".equals(s)) return n + " is on leave. Choose someone else.";
        if (!e.isAccessActive()) return n + "'s ParcelFlow access is switched off.";
        return null;
    }

    // ================= Leave =================

    public static final List<String> LEAVE_TYPES = List.of("ANNUAL", "SICK", "MATERNITY", "PATERNITY", "COMPASSIONATE", "STUDY", "UNPAID");

    /** Field problems for a leave request. balance = remaining annual days (before this request). */
    public static Map<String, String> leaveProblems(String type, LocalDate from, LocalDate to, int days, LocalDate today,
                                                    int noticeDays, double balance, boolean retroactive, String reason) {
        Map<String, String> p = new LinkedHashMap<>();
        if (type == null || !LEAVE_TYPES.contains(type)) p.put("type", "Choose the type of leave");
        if (from == null) p.put("from", "Choose the first day");
        if (to == null) p.put("to", "Choose the last day");
        if (!p.isEmpty()) return p;
        if (to.isBefore(from)) { p.put("to", "The last day is before the first day"); return p; }
        if (days <= 0) { p.put("to", "These dates have no working days"); return p; }
        if (retroactive) {
            if (reason == null || reason.isBlank()) p.put("reason", "Say why the leave is recorded after the fact");
            return p;
        }
        if (from.isBefore(today)) p.put("from", "The first day is in the past. Record it after the fact instead.");
        if ("ANNUAL".equals(type)) {
            if (from.isBefore(today.plusDays(noticeDays))) p.put("from", "Annual leave needs " + noticeDays + " days' notice");
            if (days > balance) p.put("to", "Only " + fmt(balance) + " days of annual leave left; this asks for " + days);
        }
        return p;
    }

    // ================= Probation =================

    /** Round 2: w2/w4 need phase 1 targets, m2/m3 phase 2 targets. */
    public static String probationTargetProblem(Probation p, String key) {
        if (("w2".equals(key) || "w4".equals(key)) && blank(p.getPhase1Targets())) return "Set the Phase 1 targets (weeks 1–4) before this check-in";
        if (("m2".equals(key) || "m3".equals(key)) && blank(p.getPhase2Targets())) return "Set the Phase 2 targets (months 2–3) before this check-in";
        return null;
    }

    public static Map<String, String> checkInProblems(String key, Map<String, String> ratings, String notes) {
        Map<String, String> p = new LinkedHashMap<>();
        if (key == null || !CHECK_IN_KEYS.contains(key)) p.put("key", "Choose the check-in (week 2, week 4, month 2 or month 3)");
        if (ratings == null || ratings.isEmpty()) p.put("ratings", "Rate each area");
        else {
            for (String a : PROBATION_AREAS) if (!Set.of("MEETS", "DEVELOPING", "CONCERN").contains(ratings.get(a))) { p.put("ratings", "Rate every area: " + String.join(", ", PROBATION_AREAS)); break; }
        }
        if (blank(notes)) p.put("notes", "Add notes on how it went");
        else if (ratings != null && ratings.containsValue("CONCERN") && notes.trim().length() < 15) {
            p.put("notes", "There's a concern: say what coaching or action was agreed");
        }
        return p;
    }

    public static List<String> probationDecisionProblems(Probation p, String decision, String note, String extendedTo, boolean admin) {
        List<String> out = new ArrayList<>();
        if (blank(p.getPhase1Targets()) || blank(p.getPhase2Targets())) out.add("Set the Phase 1 and Phase 2 targets first");
        if (decision == null || !Set.of("CONFIRM", "EXTEND", "REDEPLOY", "SEPARATE").contains(decision)) { out.add("Choose a decision"); return out; }
        if (p.getDecision() != null && !"EXTEND".equals(p.getDecision())) out.add("A decision has already been made");
        for (String k : List.of("w2", "w4", "m2")) {
            if (p.getCheckIns().stream().noneMatch(c -> k.equals(c.getKey()))) out.add("Record the " + label(k) + " check-in first");
        }
        if (blank(note)) out.add("Add a note explaining the decision");
        if ("SEPARATE".equals(decision)) {
            if (!admin) out.add("Only HQ can decide to separate at probation");
            boolean concern = p.getCheckIns().stream().anyMatch(c -> c.getRatings() != null && c.getRatings().containsValue("CONCERN"));
            if (!concern) out.add("Separation needs a concern recorded at an earlier check-in");
        }
        if ("EXTEND".equals(decision)) {
            if (p.getExtendedTo() != null) out.add("Probation can be extended only once");
            LocalDate ext = parseDate(extendedTo), end = parseDate(p.getEndOn());
            if (ext == null) out.add("Choose the new end date");
            else if (end != null && !ext.isAfter(end)) out.add("The new end date must be after " + p.getEndOn());
        }
        return out;
    }

    private static String label(String k) {
        return switch (k) { case "w2" -> "week 2"; case "w4" -> "week 4"; case "m2" -> "month 2"; case "m3" -> "month 3"; default -> k; };
    }

    /** Due date of each check-in from the probation start. */
    public static LocalDate checkInDue(LocalDate start, String key) {
        return switch (key) { case "w2" -> start.plusWeeks(2); case "w4" -> start.plusWeeks(4); case "m2" -> start.plusMonths(2); default -> start.plusMonths(3); };
    }

    // ================= Scorecards and reviews =================

    /** Message for the first invalid scorecard, or null. */
    public static String scorecardProblem(List<PeopleSettings.Scorecard> cards) {
        if (cards == null) return null;
        for (PeopleSettings.Scorecard c : cards) {
            String name = c.getRole() == null ? "A" : c.getRole().toLowerCase();
            if (c.getDimensions() == null || c.getDimensions().isEmpty()) return name + " scorecard: Add at least one dimension";
            double total = 0;
            for (PeopleSettings.Dimension d : c.getDimensions()) {
                if (blank(d.getLabel())) return name + " scorecard: Every dimension needs a label";
                if (d.getWeight() == null || d.getWeight() <= 0) return name + " scorecard: Every weight must be more than 0";
                total += d.getWeight();
            }
            if (Math.abs(total - 100) > 0.001) return name + " scorecard: Weights add up to " + fmt(total) + "; they must total 100";
        }
        return null;
    }

    public static double total(Review r) {
        double t = 0;
        if (r.getScores() != null) for (Review.Score s : r.getScores()) if (s.getScore() != null) t += s.getScore();
        return Math.round(t * 10) / 10.0;
    }

    /** Every dimension scored 0..weight; evidence for any score below half the weight. */
    public static List<String> reviewProblems(PeopleSettings.Scorecard card, List<Review.Score> scores) {
        List<String> p = new ArrayList<>();
        for (PeopleSettings.Dimension d : card.getDimensions()) {
            Review.Score s = scores == null ? null : scores.stream().filter(x -> d.getKey().equals(x.getKey())).findFirst().orElse(null);
            if (s == null || s.getScore() == null) { p.add(d.getLabel() + ": give a score"); continue; }
            if (s.getScore() < 0 || s.getScore() > d.getWeight()) p.add(d.getLabel() + ": the score must be between 0 and " + fmt(d.getWeight()));
            else if (s.getScore() < d.getWeight() / 2 && blank(s.getEvidence())) p.add(d.getLabel() + ": give evidence for a low score");
        }
        return p;
    }

    public static String reviewStartProblem(boolean hasPlan, String noPlanReason) {
        return !hasPlan && blank(noPlanReason) ? "No KPIs were agreed for this period. Agree them first, or say why not." : null;
    }

    public static List<String> kpiPlanProblems(PeopleSettings.Scorecard card, List<shortly.mandmcorp.dev.shortly.model.people.KpiPlan.Target> targets) {
        List<String> p = new ArrayList<>();
        for (PeopleSettings.Dimension d : card.getDimensions()) {
            boolean has = targets != null && targets.stream().anyMatch(t -> d.getKey().equals(t.getKey()) && !blank(t.getTarget()));
            if (!has) p.add(d.getLabel() + ": set a target");
        }
        return p;
    }

    /** Round 2: also blocked when any risk dimension scores under 80% of its weight. */
    public static List<String> recognitionProblems(double total, int minScore, boolean integrityFlag, int openDisciplinary,
                                                   PeopleSettings.Scorecard card, List<Review.Score> scores) {
        List<String> p = new ArrayList<>();
        if (total < minScore) p.add("The review total is " + fmt(total) + "; recognition needs " + minScore + " or more");
        if (integrityFlag) p.add("The review has an integrity flag");
        if (openDisciplinary > 0) p.add("There's an open disciplinary case");
        if (card != null && scores != null) {
            for (PeopleSettings.Dimension d : card.getDimensions()) {
                if (!RISK_DIMENSIONS.contains(d.getKey())) continue;
                Review.Score s = scores.stream().filter(x -> d.getKey().equals(x.getKey())).findFirst().orElse(null);
                if (s != null && s.getScore() != null && s.getScore() < d.getWeight() * 0.8) {
                    p.add(d.getLabel() + " scored " + fmt(s.getScore()) + " of " + fmt(d.getWeight()) + "; a weak risk score blocks rewards");
                }
            }
        }
        return p;
    }

    public static String band(double total) {
        if (total < 55) return "Unsatisfactory";
        if (total < 70) return "Needs improvement";
        if (total < 85) return "Good";
        return "Excellent";
    }

    // ================= Cases =================

    public static final Set<String> HQ_CATEGORIES = Set.of("HARASSMENT", "MANAGEMENT", "SAFETY");

    public static String routeGrievance(String category, Boolean confidential) {
        return Boolean.TRUE.equals(confidential) || (category != null && HQ_CATEGORIES.contains(category.toUpperCase())) ? "HQ" : "BRANCH";
    }

    public static Map<String, String> pipProblems(String summary, String standard, String support, List<HrCase.Checkpoint> cps) {
        Map<String, String> p = new LinkedHashMap<>();
        if (blank(summary)) p.put("summary", "Describe the performance gap");
        if (blank(standard)) p.put("standard", "State the standard expected");
        if (blank(support)) p.put("support", "Say what support will be given");
        if (cps == null || cps.isEmpty()) p.put("checkpoints", "Add at least one dated checkpoint");
        else for (HrCase.Checkpoint c : cps) {
            if (c == null || blank(c.getTarget()) || parseDate(c.getDueOn()) == null) { p.put("checkpoints", "Every checkpoint needs a date and a measurable target"); break; }
        }
        return p;
    }

    /** Round 2 PIP close/extend rules. */
    public static List<String> pipCloseProblems(HrCase c, String outcome, String note, HrCase.Checkpoint newCheckpoint, LocalDate today) {
        List<String> p = new ArrayList<>();
        if (blank(note)) p.add("Record the decision");
        if (outcome == null || !Set.of("MET", "EXTENDED", "ESCALATED").contains(outcome)) { p.add("Choose the outcome: met, extended or escalated"); return p; }
        List<HrCase.Checkpoint> cps = c.getCheckpoints() == null ? List.of() : c.getCheckpoints();
        if ("EXTENDED".equals(outcome)) {
            if (c.getExtensions() != null && c.getExtensions() >= 1) p.add("A performance plan can be extended only once");
            boolean dueMissing = cps.stream().anyMatch(x -> x.getResult() == null && parseDate(x.getDueOn()) != null && !parseDate(x.getDueOn()).isAfter(today));
            if (dueMissing) p.add("Record the results of the checkpoints already due first");
            if (newCheckpoint == null || blank(newCheckpoint.getTarget()) || parseDate(newCheckpoint.getDueOn()) == null) p.add("Add the new checkpoint with a date and target");
        } else if (cps.stream().anyMatch(x -> x.getResult() == null)) {
            p.add("Record a result for every checkpoint first");
        }
        return p;
    }

    public static List<String> disciplinaryDecisionProblems(HrCase c, String decision, String outcome, String responseWaived, boolean admin) {
        List<String> p = new ArrayList<>();
        if (blank(c.getEmployeeResponse()) && blank(responseWaived)) p.add("Record the employee's response before deciding, or say why it was waived");
        boolean evidence = c.getNotes() != null && c.getNotes().stream().anyMatch(n -> "EVIDENCE".equals(n.getKind()));
        if (!"NO_CASE".equals(outcome) && !evidence) p.add("Add at least one piece of evidence before deciding");
        if (blank(decision)) p.add("Give the reasons for the decision");
        if (outcome == null) p.add("Choose the outcome");
        if (("SUSPENSION".equals(outcome) || "DISMISSAL".equals(outcome)) && !admin) p.add("Only HQ can decide a suspension or dismissal");
        return p;
    }

    /** Most recent grievance raised by the employee in the last 365 days, or null. */
    public static HrCase recentGrievance(Collection<HrCase> cases, String employeeId, long now) {
        HrCase best = null;
        for (HrCase c : cases) {
            if (!"GRIEVANCE".equals(c.getKind()) || !Objects.equals(employeeId, c.getEmployeeId()) || c.getOpenedAt() == null) continue;
            if (c.getOpenedAt() < now - 365L * 86_400_000) continue;
            if (best == null || c.getOpenedAt() > best.getOpenedAt()) best = c;
        }
        return best;
    }

    // ================= Round 2 small rules =================

    public static Map<String, String> endAssessmentProblems(String outcome, String objectivesMet, String note, String objectives) {
        Map<String, String> p = new LinkedHashMap<>();
        if (blank(objectives)) p.put("objectives", "Write the learning and performance objectives first");
        if (outcome == null || !Set.of("SUITABLE", "EXTEND", "NOT_SUITABLE").contains(outcome)) p.put("outcome", "Choose the outcome");
        if (objectivesMet == null || !Set.of("MET", "PARTLY", "NOT_MET").contains(objectivesMet)) p.put("objectivesMet", "Say whether the objectives were met");
        if (blank(note)) p.put("note", "Add a note on the assessment");
        return p;
    }

    public static Map<String, String> payAdjustmentProblems(String kind, Double amount, Double hours, String reason, String month, Double monthlySalary) {
        Map<String, String> p = new LinkedHashMap<>();
        if (month == null || !month.matches("^\\d{4}-(0[1-9]|1[0-2])$")) p.put("month", "Choose the month (yyyy-mm)");
        if (kind == null || !Set.of("OVERTIME", "VARIABLE", "DEDUCTION").contains(kind)) p.put("kind", "Choose overtime, variable pay or a deduction");
        if (amount == null || amount <= 0) p.put("amount", "Enter an amount above 0");
        if ("OVERTIME".equals(kind) && (hours == null || hours <= 0)) p.put("hours", "Enter the overtime hours");
        if (blank(reason)) p.put("reason", "DEDUCTION".equals(kind) ? "Name the written authority for the deduction" : "Give the reason");
        else if ("DEDUCTION".equals(kind) && reason.trim().length() < 10) p.put("reason", "Name the written authority for the deduction");
        return p;
    }

    public static Map<String, String> attendanceReportProblems(LocalDate date, String kind, String reason, String expectedAt, LocalDate today, boolean onApprovedLeave) {
        Map<String, String> p = new LinkedHashMap<>();
        if (date == null) p.put("date", "Choose the day");
        else if (date.isBefore(today)) p.put("date", "A past day is corrected by your manager in the register");
        else if (date.isAfter(today.plusDays(7))) p.put("date", "You can report up to 7 days ahead");
        if (kind == null || !Set.of("LATE", "ABSENT").contains(kind)) p.put("kind", "Choose late or absent");
        if (blank(reason)) p.put("reason", "Give the reason");
        if ("LATE".equals(kind) && !isHHmm(expectedAt)) p.put("expectedAt", "Say what time you expect to arrive (HH:mm)");
        return p;
    }

    public record Concern(String employeeId, String name, int unexplained, int absences, int lates) {}

    // ================= helpers =================

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    public static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(Math.round(d * 100) / 100.0);
    }

    public static String staffNo(long seq) {
        return String.format("MM-%04d", seq);
    }
}
