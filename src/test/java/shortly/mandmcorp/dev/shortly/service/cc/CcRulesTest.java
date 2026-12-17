package shortly.mandmcorp.dev.shortly.service.cc;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.SlaState;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcPhoneLine;
import shortly.mandmcorp.dev.shortly.model.cc.CcQaReview;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;

class CcRulesTest {

    static final CcSettings S = CcRules.defaultSettings();

    static long at(int y, int m, int d, int h, int min) {
        return CcRules.epochOf(LocalDate.of(y, m, d), LocalTime.of(h, min));
    }

    @Test
    void phones() {
        assertEquals("0241234567", CcRules.normPhone("+233 24 123 4567"));
        assertEquals("0241234567", CcRules.normPhone("233241234567"));
        assertEquals("0241234567", CcRules.normPhone("241234567"));
        assertTrue(CcRules.validGhanaPhone("024-123-4567"));
        assertFalse(CcRules.validGhanaPhone("0912345678"));
        assertEquals("+233241234567", CcRules.e164("0241234567"));
        assertTrue(CcRules.phoneVariants("0241234567").containsAll(List.of("+233241234567", "233241234567", "241234567")));
        assertTrue(CcRules.maskPhone("0241234567").endsWith("4567"));
    }

    @Test
    void callingHours() {
        assertNull(CcRules.callingHoursProblems(S, at(2026, 12, 17, 9, 0)));
        assertEquals("It's outside calling hours (08:00–19:00). Call back then.", CcRules.callingHoursProblems(S, at(2026, 12, 17, 19, 0)));
        assertEquals(at(2026, 12, 18, 8, 0), CcRules.nextOpening(S.getCallingHours(), at(2026, 12, 17, 20, 30)));
        assertEquals(at(2026, 12, 17, 8, 0), CcRules.nextOpening(S.getCallingHours(), at(2026, 12, 17, 6, 0)));
    }

    @Test
    void retriesFollowSettingsAndStayInHours() {
        long now = at(2026, 12, 17, 10, 0);
        assertEquals(now + 30 * CcRules.MIN, CcRules.nextRetry(1, now, S));
        assertEquals(at(2026, 12, 18, 8, 0), CcRules.nextRetry(3, now, S)); // 18 h later is after hours
        assertNull(CcRules.nextRetry(4, now, S));
    }

    @Test
    void dispositionChecks() {
        long now = at(2026, 12, 17, 10, 0);
        assertEquals("Choose the parcel this is about",
                CcRules.dispositionProblems("INBOUND", "CHOSE_PICKUP", Map.of(), null, false, false, null, null, now, S).get("parcelId"));
        assertTrue(CcRules.dispositionProblems("PRE_DELIVERY", "CONFIRMED_HOME", Map.of("date", "2026-12-16"), null, true, false, null, null, now, S)
                .containsKey("fields.date"));
        assertTrue(CcRules.dispositionProblems("PRE_DELIVERY", "CONFIRMED_HOME", Map.of("date", "2026-12-18"), null, true, false, null, null, now, S).isEmpty());
        assertTrue(CcRules.dispositionProblems("INBOUND", "NO_ANSWER", Map.of(), null, false, false, null, null, now, S).containsKey("disposition"));
        assertTrue(CcRules.dispositionProblems("FOLLOW_UP", "CALLBACK_REQUESTED", Map.of("callbackAt", at(2026, 12, 17, 21, 0)), null, false, false,
                null, null, now, S).containsKey("fields.callbackAt"));
        assertTrue(CcRules.dispositionProblems("TICKET", "COMPLAINT", Map.of(), null, false, false, null, null, now, S).containsKey("complaintCategory"));
    }

    @Test
    void mismatchAndSuggestion() {
        assertTrue(CcRules.outcomeMismatch(true, 25, "NO_ANSWER"));
        assertFalse(CcRules.outcomeMismatch(true, 10, "NO_ANSWER"));
        assertFalse(CcRules.outcomeMismatch(true, 60, "CONFIRMED_HOME"));
        assertEquals("BUSY", CcRules.suggestedOutcome(CallStatus.BUSY, null));
        assertEquals("NO_ANSWER", CcRules.suggestedOutcome(CallStatus.NO_ANSWER, "NO_ANSWER"));
    }

    @Test
    void priorityAndWaiting() {
        long now = at(2026, 12, 17, 10, 0);
        CcTask failed = CcTask.builder().kind(TaskKind.FAILED_DELIVERY).status(TaskStatus.OPEN).dueAt(now - 60 * CcRules.MIN).codAmount(50.0).build();
        CcTask follow = CcTask.builder().kind(TaskKind.FOLLOW_UP).status(TaskStatus.OPEN).dueAt(now).build();
        CcTask urgent = CcTask.builder().kind(TaskKind.TICKET).ticketPriority(TicketPriority.URGENT).status(TaskStatus.OPEN).dueAt(now).build();
        assertEquals(60 + 6 + 10, CcRules.taskPriority(failed, now).score());
        assertEquals(80, CcRules.taskPriority(urgent, now).score());
        assertTrue(CcRules.taskPriority(failed, now).score() > CcRules.taskPriority(follow, now).score());

        CcTask claimed = CcTask.builder().kind(TaskKind.CALLBACK).status(TaskStatus.OPEN).claimedById("a").claimedByName("Ama").claimedAt(now - CcRules.MIN).build();
        assertEquals("With Ama", CcRules.waitReason(claimed, "b", now, S));
        assertNull(CcRules.waitReason(claimed, "a", now, S));
        claimed.setClaimedAt(now - 20 * CcRules.MIN); // claim expired after 15 minutes
        assertNull(CcRules.waitReason(claimed, "b", now, S));
        assertEquals("Outside calling hours", CcRules.waitReason(follow, "b", at(2026, 12, 17, 22, 0), S));
    }

    @Test
    void ticketDeadlinesAndSla() {
        long opened = at(2026, 12, 17, 9, 0);
        CcRules.Deadlines d = CcRules.ticketDeadlines(TicketPriority.URGENT, opened, S);
        assertEquals(opened + 30 * CcRules.MIN, d.firstResponseDueAt());
        assertEquals(opened + 24 * CcRules.HOUR, d.resolveDueAt());
        CcTicket t = CcTicket.builder().status(TicketStatus.OPEN).openedAt(opened).firstResponseDueAt(d.firstResponseDueAt())
                .resolveDueAt(d.resolveDueAt()).build();
        assertEquals(SlaState.OK, CcRules.slaState(t, opened + 5 * CcRules.MIN));
        assertEquals(SlaState.BREACHED, CcRules.slaState(t, opened + 31 * CcRules.MIN));
        t.setFirstResponseAt(opened + 10 * CcRules.MIN);
        assertEquals(SlaState.AT_RISK, CcRules.slaState(t, opened + 19 * CcRules.HOUR));
        t.setResolvedAt(opened + 2 * CcRules.HOUR);
        assertEquals(SlaState.MET, CcRules.slaState(t, opened + 30 * CcRules.HOUR));
    }

    @Test
    void qaScoring() {
        List<CcQaReview.Score> all = CcRules.QA_FORM.stream().map(i -> CcQaReview.Score.builder().key(i.key()).score(100).build()).toList();
        assertEquals(100, CcRules.qaTotal(all, false));
        assertEquals(0, CcRules.qaTotal(all, true));
        assertTrue(CcRules.qaProblems(all, false, null).isEmpty());
        List<CcQaReview.Score> missed = new java.util.ArrayList<>(all);
        missed.set(1, CcQaReview.Score.builder().key("accuracy").score(50).build());
        assertEquals(88, CcRules.qaTotal(missed, false)); // 100 − 25 × 0.5 = 87.5 → 88
        assertEquals("Say what was missed.", CcRules.qaProblems(missed, false, null).get("scores.accuracy"));
        assertTrue(CcRules.qaProblems(all, true, " ").containsKey("comments"));
    }

    @Test
    void templates() {
        assertTrue(CcRules.templateProblems("Hi", "SMS", "Hello {{customerName}}").isEmpty());
        assertTrue(CcRules.templateProblems("Hi", "SMS", "Hello {{nope}}").containsKey("body"));
        assertTrue(CcRules.templateProblems("Hi", "CALL", "Hello").containsKey("channel"));
        assertEquals("Hello Ama,", CcRules.fill("Hello {{customerName}}, {{date}}", Map.of("customerName", "Ama")));
    }

    @Test
    void phoneLines() {
        assertTrue(CcRules.lineProblems("0302123456", "Main", true, true, false, "o1").isEmpty());
        assertTrue(CcRules.lineProblems("0302123456", "Main", true, false, false, "o1").containsKey("outboundEnabled"));
        assertTrue(CcRules.lineProblems("0302123456", "Main", false, true, true, "o1").containsKey("number"));
        CcPhoneLine a = CcPhoneLine.builder().id("a").outboundEnabled(true).build();
        CcPhoneLine b = CcPhoneLine.builder().id("b").outboundEnabled(true).isDefault(true).build();
        CcPhoneLine c = CcPhoneLine.builder().id("c").outboundEnabled(false).build();
        assertEquals("b", CcRules.pickOutboundLine(List.of(a, b, c), null).getId());
        assertEquals("a", CcRules.pickOutboundLine(List.of(a, b, c), "a").getId());
        assertEquals("b", CcRules.pickOutboundLine(List.of(a, b, c), "c").getId());
        assertNull(CcRules.pickOutboundLine(List.of(c), null));
    }

    @Test
    void callsOnlyMoveForward() {
        assertTrue(CcRules.canMove(Direction.OUTBOUND, CallStatus.INITIATED, CallStatus.RINGING));
        assertTrue(CcRules.canMove(Direction.OUTBOUND, CallStatus.RINGING, CallStatus.COMPLETED));
        assertFalse(CcRules.canMove(Direction.OUTBOUND, CallStatus.IN_PROGRESS, CallStatus.RINGING));
        assertFalse(CcRules.canMove(Direction.OUTBOUND, CallStatus.COMPLETED, CallStatus.FAILED));
        assertTrue(CcRules.canMove(Direction.INBOUND, CallStatus.QUEUED, CallStatus.OFFERED));
        assertTrue(CcRules.canMove(Direction.INBOUND, CallStatus.OFFERED, CallStatus.QUEUED));
        assertTrue(CcRules.canMove(Direction.INBOUND, CallStatus.RINGING, CallStatus.QUEUED));
        assertFalse(CcRules.canMove(Direction.INBOUND, CallStatus.MISSED, CallStatus.IN_PROGRESS));
    }

    @Test
    void settingsValidation() {
        assertTrue(CcRules.settingsProblems(S).isEmpty());
        CcSettings bad = CcRules.defaultSettings();
        bad.setRecordingEnabled(true);
        bad.setRecordingNote(null);
        assertFalse(CcRules.settingsProblems(bad).isEmpty());
    }
}
