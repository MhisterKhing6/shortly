package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Africa's Talking Voice (telephony spec 8.4). Action and parameter names come from Africa's Talking's voice
 * documentation; confirm them on the test account. Africa's Talking doesn't sign its callbacks, so every
 * number's callback address carries a long random secret (…/hooks/africastalking/{secret}/voice).
 */
@Component
@Slf4j
public class AfricasTalkingProvider implements TelephonyProvider {

    public static final String NAME = "africastalking";

    private final String username;
    private final String apiKey;
    private final String hookSecret;
    private final String voiceUrl;
    private final String tokenUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final ObjectMapper json;

    public AfricasTalkingProvider(@Value("${telephony.africastalking.username:}") String username,
                                  @Value("${telephony.africastalking.api-key:}") String apiKey,
                                  @Value("${telephony.africastalking.hook-secret:}") String hookSecret,
                                  @Value("${telephony.africastalking.voice-url:https://voice.africastalking.com}") String voiceUrl,
                                  @Value("${telephony.africastalking.token-url:https://webrtc.africastalking.com/capability-token/request}") String tokenUrl,
                                  ObjectMapper json) {
        this.username = username;
        this.apiKey = apiKey;
        this.hookSecret = hookSecret;
        this.voiceUrl = voiceUrl.replaceAll("/+$", "");
        this.tokenUrl = tokenUrl;
        this.json = json;
    }

    @Override public String name() { return NAME; }

    @Override public String hookPath() { return NAME + "/" + hookSecret; }

    @Override public boolean configured() {
        return !username.isBlank() && !apiKey.isBlank() && hookSecret.length() >= 24;
    }

    // ---------------- REST calls ----------------

    @Override
    public ClientToken clientToken(String identity, String lineNumber, int ttlSeconds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("clientName", identity);
        body.put("phoneNumber", lineNumber);
        body.put("incoming", true);
        body.put("outgoing", true);
        body.put("expire", ttlSeconds + "s");
        HttpRequest req = HttpRequest.newBuilder(URI.create(tokenUrl)).timeout(Duration.ofSeconds(8))
                .header("apiKey", apiKey).header("Accept", "application/json").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        JsonNode res = send(req, "capability token");
        String token = res.path("token").asString(null);
        if (token == null || token.isBlank()) throw new ProviderDown("No token in the provider's answer");
        long life = res.path("lifeTimeSec").asLong(ttlSeconds);
        return new ClientToken(token, System.currentTimeMillis() + Math.min(life, ttlSeconds) * 1000L, null);
    }

    @Override
    public String ringAgentPhone(CcCall call, String fromLine, String agentPhone) {
        String form = form(Map.of("username", username, "from", fromLine, "to", agentPhone, "clientRequestId", call.getId()));
        HttpRequest req = HttpRequest.newBuilder(URI.create(voiceUrl + "/call")).timeout(Duration.ofSeconds(8))
                .header("apiKey", apiKey).header("Accept", "application/json").header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        JsonNode res = send(req, "call");
        JsonNode entry = res.path("entries").path(0);
        String status = entry.path("status").asString("");
        if (!status.equalsIgnoreCase("Queued") && !status.equalsIgnoreCase("Success")) {
            throw new ProviderDown("The provider didn't place the call: " + status + " " + res.path("errorMessage").asString(""));
        }
        return entry.path("sessionId").asString(null);
    }

    private JsonNode send(HttpRequest req, String what) {
        try {
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) throw new ProviderDown("Africa's Talking " + what + " returned " + r.statusCode());
            return json.readTree(r.body());
        } catch (ProviderDown e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderDown("Interrupted");
        } catch (Exception e) {
            throw new ProviderDown("Africa's Talking " + what + " failed: " + e.getClass().getSimpleName());
        }
    }

    // ---------------- Call instructions (XML) ----------------

    @Override
    public String answerOutbound(CcCall call, boolean record, String recordingNotice, int ringTimeoutSeconds) {
        // <Dial> has no ring timeout attribute; the provider's own timeout applies (check on the test account).
        StringBuilder x = new StringBuilder("<Response>");
        if (record && recordingNotice != null) x.append(say(recordingNotice));
        x.append("<Dial phoneNumbers=\"").append(attr(call.getCustomerPhone())).append("\" callerId=\"").append(attr(call.getFromNumber()))
                .append("\" record=\"").append(record).append("\" sequential=\"true\"/>");
        return x.append("</Response>").toString();
    }

    @Override
    public String answerInbound(CcCall call, InboundStep s) {
        StringBuilder x = new StringBuilder("<Response>");
        switch (s.kind()) {
            case REJECT -> { return reject(); }
            case HANG_UP_SAY -> x.append(say(s.say()));
            case CLOSED_VOICEMAIL, VOICEMAIL -> x.append("<Record finishOnKey=\"#\" maxLength=\"120\" trimSilence=\"true\" playBeep=\"true\" callbackUrl=\"")
                    .append(attr(s.recordUrl())).append("\">").append(say(s.say())).append("</Record>");
            case MENU, BUSY_CHOICE -> x.append("<GetDigits timeout=\"").append(Math.max(3, s.timeoutSeconds())).append("\" numDigits=\"1\" callbackUrl=\"")
                    .append(attr(s.callbackUrl())).append("\">").append(say(s.say())).append("</GetDigits>")
                    // No key pressed: the provider carries on with the next action.
                    .append("<Redirect>").append(esc(s.callbackUrl())).append("</Redirect>");
            case QUEUE -> {
                if (s.say() != null) x.append(say(s.say()));
                x.append("<Enqueue name=\"").append(attr(call.getId())).append("\"");
                if (s.holdMusicUrl() != null && !s.holdMusicUrl().isBlank()) x.append(" holdMusic=\"").append(attr(s.holdMusicUrl())).append("\"");
                x.append("/>");
            }
        }
        return x.append("</Response>").toString();
    }

    @Override
    public String connectAgent(CcCall call) {
        return "<Response><Dequeue phoneNumber=\"" + attr(call.getToNumber()) + "\" name=\"" + attr(call.getId()) + "\"/></Response>";
    }

    @Override public String reject() { return "<Response><Reject/></Response>"; }
    @Override public String ok() { return ""; }
    @Override public String contentType() { return "application/xml"; }

    // Africa's Talking has no REST call to end, hold, stop recording or send digits on a live call: the browser
    // kit does those itself (mute/hold/dtmf/hangup), and in phone mode the agent uses their phone.
    @Override public boolean hangup(CcCall call) { return false; }
    @Override public boolean hold(CcCall call, boolean on) { return false; }
    @Override public boolean stopRecording(CcCall call) { return false; }
    @Override public boolean sendDigits(CcCall call, String digits) { return false; }

    @Override
    public boolean deleteRecording(String url) {
        // No delete API was found in Africa's Talking's documentation: confirm on the test account.
        log.info("Africa's Talking recording can't be deleted through the API; it stays at the provider until they remove it.");
        return false;
    }

    // ---------------- Notifications ----------------

    @Override
    public boolean verify(String pathSecret, Map<String, String> headers, String fullUrl, Map<String, String> params) {
        if (hookSecret.length() < 24 || pathSecret == null) return false;
        return MessageDigest.isEqual(hookSecret.getBytes(StandardCharsets.UTF_8), pathSecret.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public ProviderEvent parse(Map<String, String> p) {
        String session = p.get("sessionId");
        boolean active = "1".equals(p.get("isActive"));
        String dialed = blankToNull(p.get("clientDialedNumber"));
        String caller = p.getOrDefault("callerNumber", "");
        boolean fromClient = dialed != null || caller.contains(".agent-");
        String identity = null;
        int dot = caller.indexOf(".agent-");
        if (dot >= 0) identity = caller.substring(dot + 1);
        String callId = blankToNull(p.get("callId"));
        if (callId == null) callId = blankToNull(p.get("clientRequestId"));
        if (callId == null && dialed != null) callId = dialed;
        Integer duration = intOf(p.get("durationInSeconds"));
        Integer dialDuration = intOf(p.get("dialDurationInSeconds"));
        boolean answered = (dialDuration != null && dialDuration > 0) || blankToNull(p.get("dialStartTime")) != null
                || "Answered".equalsIgnoreCase(p.get("callSessionState")) || "Active".equalsIgnoreCase(p.get("callSessionState"));
        String cause = blankToNull(p.get("hangupCause"));
        ProviderEvent.Outcome outcome = ProviderEvent.Outcome.NONE;
        if (!active) {
            String c = cause == null ? "" : cause.toUpperCase(Locale.ROOT);
            if (answered && (dialDuration == null || dialDuration > 0)) outcome = ProviderEvent.Outcome.COMPLETED;
            else if (c.contains("BUSY")) outcome = ProviderEvent.Outcome.BUSY;
            else if (c.contains("NO_ANSWER") || c.contains("NO_USER_RESPONSE") || c.contains("ALLOTTED_TIMEOUT")) outcome = ProviderEvent.Outcome.NO_ANSWER;
            else if (c.contains("ORIGINATOR_CANCEL")) outcome = ProviderEvent.Outcome.CANCELLED;
            else if (c.equals("NORMAL_CLEARING") || c.isEmpty()) outcome = answered ? ProviderEvent.Outcome.COMPLETED : ProviderEvent.Outcome.NO_ANSWER;
            else outcome = ProviderEvent.Outcome.FAILED;
        }
        String state = p.getOrDefault("callSessionState", "");
        String eventId = NAME + "|" + session + "|" + (active ? "1" : "0") + "|" + state + "|" + nz(p.get("dtmfDigits")) + "|"
                + nz(p.get("recordingUrl")) + "|" + nz(p.get("durationInSeconds")) + "|" + nz(p.get("dialDurationInSeconds"));
        return new ProviderEvent(eventId, session, callId, "Inbound".equalsIgnoreCase(p.get("direction")), active, fromClient, identity,
                answered, null, dialDuration != null ? dialDuration : duration, doubleOf(p.get("amount")), blankToNull(p.get("currencyCode")),
                cause == null ? state : cause, blankToNull(p.get("recordingUrl")), blankToNull(p.get("dtmfDigits")),
                blankToNull(p.get("callerNumber")), blankToNull(p.get("destinationNumber")), outcome);
    }

    @Override
    public InputStream downloadRecording(String url) {
        if (url == null || !url.startsWith("https://")) throw new ProviderDown("Recording address isn't https");
        try {
            HttpResponse<InputStream> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() / 100 != 2) throw new ProviderDown("Recording download returned " + r.statusCode());
            return r.body();
        } catch (ProviderDown e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderDown("Interrupted");
        } catch (Exception e) {
            throw new ProviderDown("Recording download failed: " + e.getClass().getSimpleName());
        }
    }

    // ---------------- Helpers ----------------

    private static String say(String text) {
        return "<Say voice=\"en-US-Standard-C\">" + esc(text) + "</Say>";
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static String attr(String s) { return esc(s); }

    private static String form(Map<String, String> m) {
        return m.entrySet().stream().map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
    private static String nz(String s) { return s == null ? "" : s; }

    private static Integer intOf(String s) {
        try { return s == null || s.isBlank() ? null : (int) Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return null; }
    }

    private static Double doubleOf(String s) {
        try { return s == null || s.isBlank() ? null : Double.parseDouble(s.trim().replaceAll("[^0-9.\\-]", "")); } catch (NumberFormatException e) { return null; }
    }

}
