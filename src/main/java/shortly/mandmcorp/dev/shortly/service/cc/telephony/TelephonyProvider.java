package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import shortly.mandmcorp.dev.shortly.model.cc.CcCall;

/**
 * One class per phone provider behind this interface (telephony spec 8.3), so the rest of the code never
 * names a provider. Answers are the provider's own call instructions (Africa's Talking XML, TwiML…).
 */
public interface TelephonyProvider {

    String name();

    /** The secret part of this provider's notification addresses ("{provider}/{secret}"); never logged. */
    String hookPath();

    /** True when keys are configured. */
    boolean configured();

    record ClientToken(String token, long expiresAt, List<Map<String, Object>> iceServers) {}

    /** A short-lived token for the browser calling kit: incoming for this identity, outgoing only through our voice address. */
    ClientToken clientToken(String identity, String lineNumber, int ttlSeconds);

    /** Phone mode: ring the agent's phone from the line. Returns the provider's id for that leg. */
    String ringAgentPhone(CcCall call, String fromLine, String agentPhone);

    /** Dial the customer number stored on the call, from its fromNumber. */
    String answerOutbound(CcCall call, boolean record, String recordingNotice, int ringTimeoutSeconds);

    /** What an incoming call hears next. */
    String answerInbound(CcCall call, InboundStep step);

    /** Connect the agent who answers an offer to the caller waiting for them. */
    String connectAgent(CcCall call);

    String reject();

    /** The empty answer to a notification that needs no instructions. */
    String ok();

    String contentType();

    /** False when the provider can't do it through its API (the caller decides what that means). */
    boolean hangup(CcCall call);

    boolean hold(CcCall call, boolean on);

    boolean stopRecording(CcCall call);

    boolean sendDigits(CcCall call, String digits);

    boolean deleteRecording(String url);

    /** Checks a notification is genuine: a signature, or the secret in the address. */
    boolean verify(String pathSecret, Map<String, String> headers, String fullUrl, Map<String, String> params);

    ProviderEvent parse(Map<String, String> params);

    InputStream downloadRecording(String url);

    /** What an incoming call should hear next. */
    record InboundStep(Kind kind, String say, String callbackUrl, String recordUrl, String holdMusicUrl, int timeoutSeconds) {
        public enum Kind { CLOSED_VOICEMAIL, MENU, BUSY_CHOICE, QUEUE, VOICEMAIL, REJECT, HANG_UP_SAY }
    }

    /** A provider notification in our terms. */
    record ProviderEvent(String eventId, String providerCallId, String callId, boolean inbound, boolean active, boolean fromClient,
                         String clientIdentity, boolean answered, Long answeredAt, Integer durationSeconds, Double cost, String currency,
                         String endReason, String recordingUrl, String digits, String callerNumber, String destinationNumber,
                         Outcome outcome) {
        /** How the call ended, when it did. */
        public enum Outcome { NONE, COMPLETED, NO_ANSWER, BUSY, FAILED, CANCELLED }
    }
}
