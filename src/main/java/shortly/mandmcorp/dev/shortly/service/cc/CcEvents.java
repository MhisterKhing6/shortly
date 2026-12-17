package shortly.mandmcorp.dev.shortly.service.cc;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import tools.jackson.databind.ObjectMapper;

/**
 * Live events over the /ws/contact WebSocket (telephony spec 6.3). Plain JSON frames, one event each:
 * { type, at, call?, agent?, queue? }. Sessions live in memory, so with several server instances an
 * event only reaches sockets on the instance that sent it (polling GET /agents/me still works).
 */
@Service
@Slf4j
public class CcEvents {

    public record Viewer(String userId, String companyId, String officeId, UserRole role) {
        boolean supervisorOf(String companyId, String officeId) {
            if (!Objects.equals(this.companyId, companyId)) return false;
            if (role == UserRole.ADMIN || role == UserRole.SUPERADMIN) return true;
            return role == UserRole.MANAGER && Objects.equals(this.officeId, officeId);
        }
    }

    private final Map<WebSocketSession, Viewer> sessions = new ConcurrentHashMap<>();
    private final ObjectMapper json;

    public CcEvents(ObjectMapper json) {
        this.json = json;
    }

    public void register(WebSocketSession s, Viewer v) { sessions.put(s, v); }
    public void unregister(WebSocketSession s) { sessions.remove(s); }

    /** call.updated to the call's agent and the station's supervisors. */
    public void callUpdated(String companyId, String officeId, String agentId, Object call) {
        send("call.updated", Map.of("call", call), v -> Objects.equals(v.userId(), agentId) || v.supervisorOf(companyId, officeId));
    }

    public void callIncoming(String agentId, Object call) {
        send("call.incoming", Map.of("call", call), v -> Objects.equals(v.userId(), agentId));
    }

    public void offerEnded(String agentId, Object call) {
        send("call.offer_ended", Map.of("call", call), v -> Objects.equals(v.userId(), agentId));
    }

    public void agentUpdated(String companyId, String officeId, Map<String, Object> agent) {
        Object id = agent.get("agentId");
        send("agent.updated", Map.of("agent", agent), v -> Objects.equals(v.userId(), id) || v.supervisorOf(companyId, officeId));
    }

    /** queue.updated to the station's agents and supervisors. */
    public void queueUpdated(String companyId, String officeId, Map<String, Object> queue) {
        send("queue.updated", Map.of("queue", queue), v -> Objects.equals(v.companyId(), companyId)
                && (Objects.equals(v.officeId(), officeId) || v.role() == UserRole.ADMIN || v.role() == UserRole.SUPERADMIN));
    }

    public void send(String type, Map<String, Object> payload, Predicate<Viewer> to) {
        if (sessions.isEmpty()) return;
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", type);
        frame.put("at", System.currentTimeMillis());
        frame.putAll(payload);
        String text;
        try {
            text = json.writeValueAsString(frame);
        } catch (RuntimeException e) {
            log.warn("Could not write {} event: {}", type, e.getMessage());
            return;
        }
        TextMessage msg = new TextMessage(text);
        sessions.forEach((s, v) -> {
            if (!to.test(v)) return;
            if (!s.isOpen()) { sessions.remove(s); return; }
            try {
                synchronized (s) { s.sendMessage(msg); }
            } catch (IOException | IllegalStateException e) {
                sessions.remove(s);
            }
        });
    }
}
