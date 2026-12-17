package shortly.mandmcorp.dev.shortly.service.cc;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.config.security.JWTConfig;
import shortly.mandmcorp.dev.shortly.enums.AppModule;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.security.UserDetailService;
import shortly.mandmcorp.dev.shortly.service.modules.CompanyProductsCache;
import shortly.mandmcorp.dev.shortly.utils.ModuleAccess;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * /ws/contact: the first frame must be {"type":"auth","token":"<access token>"} within 5 seconds, else the socket
 * closes (4401). After that the server only pushes events (call.incoming, call.updated, call.offer_ended,
 * agent.updated, queue.updated); clients may send {"type":"ping"}.
 */
@Component
@Slf4j
public class CcSocketHandler extends TextWebSocketHandler {

    static final String VIEWER = "ccViewer";
    static final CloseStatus UNAUTHORISED = new CloseStatus(4401, "Sign in again");
    static final CloseStatus FORBIDDEN = new CloseStatus(4403, "No access to the contact centre");

    private final CcEvents events;
    private final JWTConfig jwt;
    private final UserDetailService users;
    private final CompanyProductsCache products;
    private final ObjectMapper json;

    public CcSocketHandler(CcEvents events, JWTConfig jwt, UserDetailService users, CompanyProductsCache products, ObjectMapper json) {
        this.events = events;
        this.jwt = jwt;
        this.users = users;
        this.products = products;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession s) {
        CompletableFuture.runAsync(() -> {
            if (s.isOpen() && !s.getAttributes().containsKey(VIEWER)) close(s, UNAUTHORISED);
        }, CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS));
    }

    @Override
    protected void handleTextMessage(WebSocketSession s, TextMessage msg) throws IOException {
        JsonNode frame;
        try {
            frame = json.readTree(msg.getPayload());
        } catch (RuntimeException e) {
            close(s, CloseStatus.BAD_DATA);
            return;
        }
        String type = frame.path("type").asString("");
        if (!s.getAttributes().containsKey(VIEWER)) {
            if (!"auth".equals(type)) { close(s, UNAUTHORISED); return; }
            User u = authenticate(frame.path("token").asString(null));
            if (u == null) { close(s, UNAUTHORISED); return; }
            if (!allowed(u)) { close(s, FORBIDDEN); return; }
            CcEvents.Viewer v = new CcEvents.Viewer(u.getUserId(), u.getCompanyId(), CcAccess.officeOf(u), u.getRole());
            s.getAttributes().put(VIEWER, v);
            events.register(s, v);
            send(s, Map.of("type", "auth.ok", "at", System.currentTimeMillis()));
            return;
        }
        if ("ping".equals(type)) send(s, Map.of("type", "pong", "at", System.currentTimeMillis()));
    }

    private User authenticate(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            String phone = jwt.extractPhoneNumber(token);
            if (phone == null || !jwt.validateToken(token, phone)) return null;
            UserDetails d = users.loadUserByUsername(phone);
            return d instanceof User u ? u : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean allowed(User u) {
        UserRole r = u.getRole();
        if (r != UserRole.CALLCENTER && r != UserRole.MANAGER && r != UserRole.ADMIN && r != UserRole.SUPERADMIN) return false;
        return ModuleAccess.allowed(ModuleAccess.Need.CONTACT_CENTRE, r, u.getModules(), products.products(u.getCompanyId()));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession s, CloseStatus status) {
        events.unregister(s);
    }

    @Override
    public void handleTransportError(WebSocketSession s, Throwable e) {
        events.unregister(s);
    }

    private void send(WebSocketSession s, Map<String, Object> m) throws IOException {
        synchronized (s) {
            if (s.isOpen()) s.sendMessage(new TextMessage(json.writeValueAsString(m)));
        }
    }

    private static void close(WebSocketSession s, CloseStatus status) {
        try { s.close(status); } catch (IOException ignored) { }
    }
}
