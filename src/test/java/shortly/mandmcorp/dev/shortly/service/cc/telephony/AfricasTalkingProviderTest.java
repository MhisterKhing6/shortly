package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.TelephonyProvider.InboundStep;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.TelephonyProvider.ProviderEvent;
import tools.jackson.databind.json.JsonMapper;

class AfricasTalkingProviderTest {

    static final String SECRET = "s3cret-s3cret-s3cret-s3cret";
    final AfricasTalkingProvider at = new AfricasTalkingProvider("sandbox", "key", SECRET, "https://voice.africastalking.com",
            "https://webrtc.africastalking.com/capability-token/request", JsonMapper.builder().build());

    @Test
    void verifiesTheSecretInTheAddress() {
        assertTrue(at.configured());
        assertTrue(at.verify(SECRET, Map.of(), "", Map.of()));
        assertFalse(at.verify("wrong", Map.of(), "", Map.of()));
        assertFalse(at.verify(null, Map.of(), "", Map.of()));
        assertEquals("africastalking/" + SECRET, at.hookPath());
    }

    @Test
    void parsesAnswerAndEnd() {
        ProviderEvent start = at.parse(Map.of("isActive", "1", "sessionId", "ATVId_1", "direction", "Inbound",
                "callerNumber", "+233241234567", "destinationNumber", "+233302123456"));
        assertTrue(start.active());
        assertTrue(start.inbound());
        assertFalse(start.fromClient());
        assertEquals(ProviderEvent.Outcome.NONE, start.outcome());

        ProviderEvent end = at.parse(Map.of("isActive", "0", "sessionId", "ATVId_1", "direction", "Outbound",
                "clientDialedNumber", "call123", "callerNumber", "sandbox.agent-u1", "dialStartTime", "2026-12-17 10:00:00",
                "dialDurationInSeconds", "42", "amount", "0.35", "currencyCode", "GHS", "hangupCause", "NORMAL_CLEARING"));
        assertFalse(end.active());
        assertTrue(end.fromClient());
        assertEquals("agent-u1", end.clientIdentity());
        assertEquals("call123", end.callId());
        assertEquals(42, end.durationSeconds());
        assertEquals(0.35, end.cost());
        assertEquals(ProviderEvent.Outcome.COMPLETED, end.outcome());

        assertEquals(ProviderEvent.Outcome.BUSY, at.parse(Map.of("isActive", "0", "sessionId", "x", "hangupCause", "USER_BUSY")).outcome());
        assertEquals(ProviderEvent.Outcome.NO_ANSWER, at.parse(Map.of("isActive", "0", "sessionId", "x", "hangupCause", "NO_ANSWER")).outcome());
    }

    @Test
    void buildsEscapedInstructions() {
        CcCall call = CcCall.builder().id("c1").customerPhone("+233241234567").fromNumber("+233302123456").toNumber("+233302123456").build();
        String dial = at.answerOutbound(call, true, "Calls may be recorded & checked.", 30);
        assertTrue(dial.contains("<Dial phoneNumbers=\"+233241234567\" callerId=\"+233302123456\" record=\"true\""));
        assertTrue(dial.contains("recorded &amp; checked"));
        String queue = at.answerInbound(call, new InboundStep(InboundStep.Kind.QUEUE, "Please hold", null, null, "https://x/m.mp3", 0));
        assertTrue(queue.contains("<Enqueue name=\"c1\" holdMusic=\"https://x/m.mp3\"/>"));
        String menu = at.answerInbound(call, new InboundStep(InboundStep.Kind.BUSY_CHOICE, "Press 1", "https://h/digits?callId=c1&step=busy", null, null, 6));
        assertTrue(menu.contains("callbackUrl=\"https://h/digits?callId=c1&amp;step=busy\""));
        assertEquals("<Response><Dequeue phoneNumber=\"+233302123456\" name=\"c1\"/></Response>", at.connectAgent(call));
        assertEquals("<Response><Reject/></Response>", at.answerInbound(call, new InboundStep(InboundStep.Kind.REJECT, null, null, null, null, 0)));
    }
}
