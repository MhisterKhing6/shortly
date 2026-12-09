package shortly.mandmcorp.dev.shortly.service.people;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;
import shortly.mandmcorp.dev.shortly.model.people.Probation;
import shortly.mandmcorp.dev.shortly.model.people.Review;
import shortly.mandmcorp.dev.shortly.model.people.TrainingRecord;

class PeopleRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);

    @Test
    void workingDaysSkipSundaysHolidaysAndOptionalSaturdays() {
        // Mon 2026-12-21 .. Sun 2026-12-27; 25th and 26th are holidays
        List<String> hol = List.of("2026-12-25", "2026-12-26");
        assertEquals(4, PeopleRules.workingDays(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27), true, hol));
        assertEquals(4, PeopleRules.workingDays(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27), false, hol));
        assertEquals(6, PeopleRules.workingDays(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20), true, List.of()));
        assertEquals(5, PeopleRules.workingDays(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20), false, List.of()));
    }

    @Test
    void lateAfterGrace() {
        long at0738 = LocalDate.of(2026, 12, 9).atTime(7, 38).atZone(PeopleRules.ZONE).toInstant().toEpochMilli();
        long at0741 = LocalDate.of(2026, 12, 9).atTime(7, 41).atZone(PeopleRules.ZONE).toInstant().toEpochMilli();
        assertEquals("PRESENT", PeopleRules.attendanceStatusOf("2026-12-09", "07:30", at0738, 10));
        assertEquals("LATE", PeopleRules.attendanceStatusOf("2026-12-09", "07:30", at0741, 10));
        assertEquals("ABSENT", PeopleRules.attendanceStatusOf("2026-12-09", "07:30", null, 10));
    }

    private static TrainingRecord rec(String comp, Long authorizedAt, String refresherDue) {
        return TrainingRecord.builder().competency(comp).explainedAt(1L).demonstratedAt(2L).supervisedPracticeAt(3L).assessedAt(4L)
                .assessmentScore(90).assessmentPassed(true).authorizedAt(authorizedAt).refresherDueOn(refresherDue).build();
    }

    @Test
    void trainingStatesAndGate() {
        assertEquals(PeopleRules.NOT_STARTED, PeopleRules.trainingState(null, TODAY));
        assertEquals(PeopleRules.READY, PeopleRules.trainingState(rec("pod", null, null), TODAY));
        assertEquals(PeopleRules.SIGNED_OFF, PeopleRules.trainingState(rec("pod", 5L, "2027-12-01"), TODAY));
        assertEquals(PeopleRules.REFRESHER_DUE, PeopleRules.trainingState(rec("pod", 5L, "2026-12-20"), TODAY));
        assertEquals(PeopleRules.LAPSED, PeopleRules.trainingState(rec("pod", 5L, "2026-10-01"), TODAY));

        Map<String, TrainingRecord> m = new HashMap<>();
        m.put("cash_collection", rec("cash_collection", 5L, "2027-12-01"));
        m.put("pod", rec("pod", 5L, "2026-12-20")); // refresher due still counts
        m.put("parcel_custody", rec("parcel_custody", 5L, "2026-10-01")); // lapsed doesn't
        List<String> untrained = PeopleRules.untrainedControlled("RIDER", m, TODAY);
        assertEquals(List.of("parcel_custody", "safe_riding"), untrained);
        assertEquals("Fiifi Quaye isn't signed off yet for: parcel custody and handover; daily inspection and safe riding. Training comes first (SOP HR-010).",
                PeopleRules.trainingGateMessage("Fiifi Quaye", untrained));
    }

    @Test
    void signOffNeedsEveryStepInOrderAndAPass() {
        assertFalse(PeopleRules.signOffProblems(null, 80).isEmpty());
        TrainingRecord r = rec("pod", null, null);
        assertTrue(PeopleRules.signOffProblems(r, 80).isEmpty());
        r.setAssessmentScore(70);
        assertFalse(PeopleRules.signOffProblems(r, 80).isEmpty());
        assertEquals("Record the demonstration first", PeopleRules.stepProblem(TrainingRecord.builder().explainedAt(1L).build(), "supervised"));
    }

    private static Employee emp(String status) {
        return Employee.builder().name("Kwame Asante").status(status).startDate("2026-01-01").accessActive(true).build();
    }

    @Test
    void availabilityGate() {
        assertEquals("Kwame Asante has left M&M and can't be given work.", PeopleRules.availabilityProblem(emp("SEPARATED"), TODAY, null, null, null));
        assertNotNull(PeopleRules.availabilityProblem(emp("SUSPENDED"), TODAY, null, null, null));
        assertEquals("Kwame Asante's final day was 2026-12-08. Close the exit instead.",
                PeopleRules.availabilityProblem(emp("NOTICE"), TODAY, null, null, "2026-12-08"));
        assertNull(PeopleRules.availabilityProblem(emp("NOTICE"), TODAY, null, null, "2026-12-09"));
        assertEquals("Kwame Asante is on annual leave until 2026-12-12. Choose someone else, or cancel the leave first.",
                PeopleRules.availabilityProblem(emp("CONFIRMED"), TODAY, "ANNUAL", "2026-12-12", null));
        Employee noAccess = emp("CONFIRMED");
        noAccess.setAccessActive(false);
        assertNotNull(PeopleRules.availabilityProblem(noAccess, TODAY, null, null, null));
        assertNull(PeopleRules.availabilityProblem(emp("CONFIRMED"), TODAY, null, null, null));
    }

    @Test
    void leaveRules() {
        LocalDate f = TODAY.plusDays(3), t = TODAY.plusDays(4);
        assertTrue(PeopleRules.leaveProblems("ANNUAL", f, t, 2, TODAY, 7, 15, false, null).containsKey("from"), "notice");
        assertTrue(PeopleRules.leaveProblems("SICK", f, t, 2, TODAY, 7, 15, false, null).isEmpty());
        assertTrue(PeopleRules.leaveProblems("ANNUAL", TODAY.plusDays(10), TODAY.plusDays(30), 18, TODAY, 7, 15, false, null).containsKey("to"), "balance");
        assertTrue(PeopleRules.leaveProblems("SICK", TODAY.minusDays(3), TODAY.minusDays(2), 2, TODAY, 7, 15, true, null).containsKey("reason"));
        assertTrue(PeopleRules.leaveProblems("SICK", TODAY.minusDays(3), TODAY.minusDays(2), 2, TODAY, 7, 15, true, "sick note").isEmpty());
        assertTrue(PeopleRules.leaveProblems("SICK", t, f, 0, TODAY, 7, 15, false, null).containsKey("to"));
    }

    private static Probation probation(boolean targets, boolean concern, String... keys) {
        Probation p = Probation.builder().startOn("2026-09-01").endOn("2026-12-01").build();
        if (targets) { p.setPhase1Targets("learn"); p.setPhase2Targets("work"); }
        for (String k : keys) p.getCheckIns().add(Probation.CheckIn.builder().key(k).ratings(Map.of("conduct", concern && k.equals("w4") ? "CONCERN" : "MEETS")).build());
        return p;
    }

    @Test
    void probationRules() {
        assertNotNull(PeopleRules.probationTargetProblem(probation(false, false), "w2"));
        assertNull(PeopleRules.probationTargetProblem(probation(true, false), "m3"));
        assertTrue(PeopleRules.probationDecisionProblems(probation(true, false, "w2", "w4", "m2"), "CONFIRM", "good", null, false).isEmpty());
        assertFalse(PeopleRules.probationDecisionProblems(probation(true, false, "w2", "w4"), "CONFIRM", "good", null, false).isEmpty());
        assertFalse(PeopleRules.probationDecisionProblems(probation(false, false, "w2", "w4", "m2"), "CONFIRM", "good", null, false).isEmpty());
        assertFalse(PeopleRules.probationDecisionProblems(probation(true, false, "w2", "w4", "m2"), "SEPARATE", "x", null, true).isEmpty(), "needs a concern");
        assertTrue(PeopleRules.probationDecisionProblems(probation(true, true, "w2", "w4", "m2"), "SEPARATE", "x", null, true).isEmpty());
        assertFalse(PeopleRules.probationDecisionProblems(probation(true, false, "w2", "w4", "m2"), "EXTEND", "x", "2026-11-01", false).isEmpty());
        Map<String, String> ratings = new HashMap<>();
        PeopleRules.PROBATION_AREAS.forEach(a -> ratings.put(a, "MEETS"));
        ratings.put("safety", "CONCERN");
        assertTrue(PeopleRules.checkInProblems("w2", ratings, "ok").containsKey("notes"));
        assertTrue(PeopleRules.checkInProblems("w2", ratings, "Agreed weekly coaching on safe riding").isEmpty());
    }

    @Test
    void scorecardsReviewsAndRecognition() {
        List<PeopleSettings.Scorecard> cards = new ArrayList<>(PeopleRules.defaultScorecards());
        assertNull(PeopleRules.scorecardProblem(cards));
        PeopleSettings.Scorecard rider = cards.get(1);
        rider.getDimensions().get(0).setWeight(30.0);
        assertEquals("rider scorecard: Weights add up to 105; they must total 100", PeopleRules.scorecardProblem(cards));
        rider.getDimensions().get(0).setWeight(25.0);

        List<Review.Score> scores = new ArrayList<>();
        for (PeopleSettings.Dimension d : rider.getDimensions()) scores.add(Review.Score.builder().key(d.getKey()).score(d.getWeight()).build());
        assertTrue(PeopleRules.reviewProblems(rider, scores).isEmpty());
        scores.get(0).setScore(5.0);
        assertEquals(1, PeopleRules.reviewProblems(rider, scores).size(), "low score needs evidence");
        scores.get(0).setEvidence("missed deliveries");
        assertTrue(PeopleRules.reviewProblems(rider, scores).isEmpty());

        scores.get(0).setScore(25.0);
        assertTrue(PeopleRules.recognitionProblems(100, 85, false, 0, rider, scores).isEmpty());
        scores.stream().filter(s -> s.getKey().equals("cash")).findFirst().get().setScore(15.0); // 75% of 20
        assertEquals(1, PeopleRules.recognitionProblems(95, 85, false, 0, rider, scores).size(), "weak risk score blocks");
        assertEquals("Good", PeopleRules.band(70));
        assertEquals("Needs improvement", PeopleRules.band(69.9));
    }

    @Test
    void casesRouting() {
        assertEquals("HQ", PeopleRules.routeGrievance("HARASSMENT", false));
        assertEquals("HQ", PeopleRules.routeGrievance("PAY", true));
        assertEquals("BRANCH", PeopleRules.routeGrievance("PAY", false));
        HrCase pip = HrCase.builder().checkpoints(new ArrayList<>(List.of(HrCase.Checkpoint.builder().dueOn("2026-12-01").target("x").build()))).extensions(0).build();
        assertFalse(PeopleRules.pipCloseProblems(pip, "MET", "ok", null, TODAY).isEmpty(), "results first");
        assertFalse(PeopleRules.pipCloseProblems(pip, "EXTENDED", "ok", HrCase.Checkpoint.builder().dueOn("2027-01-10").target("y").build(), TODAY).isEmpty(), "due checkpoint needs a result");
        pip.getCheckpoints().get(0).setResult("PARTLY");
        assertTrue(PeopleRules.pipCloseProblems(pip, "EXTENDED", "ok", HrCase.Checkpoint.builder().dueOn("2027-01-10").target("y").build(), TODAY).isEmpty());
        pip.setExtensions(1);
        assertFalse(PeopleRules.pipCloseProblems(pip, "EXTENDED", "ok", HrCase.Checkpoint.builder().dueOn("2027-02-10").target("y").build(), TODAY).isEmpty(), "once only");

        HrCase dis = HrCase.builder().build();
        assertEquals(2, PeopleRules.disciplinaryDecisionProblems(dis, "reasons", "WRITTEN_WARNING", null, false).size(),
                "needs the response (or a waiver) and evidence");
        assertTrue(PeopleRules.disciplinaryDecisionProblems(dis, "reasons", "NO_CASE", "Employee declined to respond in writing", false).isEmpty());
        assertFalse(PeopleRules.disciplinaryDecisionProblems(dis, "reasons", "DISMISSAL", "waived", false).isEmpty());

        long now = System.currentTimeMillis();
        HrCase g = HrCase.builder().kind("GRIEVANCE").employeeId("e1").openedAt(now - 100L * 86_400_000).ref("GRV-1").build();
        HrCase old = HrCase.builder().kind("GRIEVANCE").employeeId("e1").openedAt(now - 400L * 86_400_000).ref("GRV-0").build();
        assertEquals("GRV-1", PeopleRules.recentGrievance(List.of(old, g), "e1", now).getRef());
        assertNull(PeopleRules.recentGrievance(List.of(old), "e1", now));
    }

    @Test
    void roundTwoSmallRules() {
        assertTrue(PeopleRules.payAdjustmentProblems("OVERTIME", 100.0, null, "Sunday shift", "2026-12", 1000.0).containsKey("hours"));
        assertTrue(PeopleRules.payAdjustmentProblems("DEDUCTION", 100.0, null, "loan", "2026-12", 1000.0).containsKey("reason"));
        assertTrue(PeopleRules.payAdjustmentProblems("DEDUCTION", 100.0, null, "Signed loan agreement of 2026-11-02", "2026-12", 1000.0).isEmpty());
        assertTrue(PeopleRules.attendanceReportProblems(TODAY.minusDays(1), "ABSENT", "sick", null, TODAY, false).containsKey("date"));
        assertTrue(PeopleRules.attendanceReportProblems(TODAY.plusDays(8), "ABSENT", "sick", null, TODAY, false).containsKey("date"));
        assertTrue(PeopleRules.attendanceReportProblems(TODAY, "LATE", "traffic", null, TODAY, false).containsKey("expectedAt"));
        assertTrue(PeopleRules.attendanceReportProblems(TODAY, "LATE", "traffic", "09:00", TODAY, false).isEmpty());
        assertFalse(PeopleRules.endAssessmentProblems("SUITABLE", "MET", "good", null).isEmpty());
        assertTrue(PeopleRules.endAssessmentProblems("SUITABLE", "MET", "good", "learn intake").isEmpty());
        assertNotNull(PeopleRules.reviewStartProblem(false, null));
        assertNull(PeopleRules.reviewStartProblem(false, "New starter"));
        assertEquals(List.of("CONTRACT", "ID_CARD", "POLICY_ACK", "SSNIT", "DRIVING_LICENCE", "GUARANTOR"), PeopleRules.requiredFileDocs("RIDER", "PERMANENT"));
        assertEquals(9, PeopleRules.ONBOARDING_ITEMS.size());
    }
}
