package shortly.mandmcorp.dev.shortly.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import shortly.mandmcorp.dev.shortly.service.cc.CcSocketHandler;

/** Live contact-centre events at /ws/contact (telephony spec 6.4). Login is the first frame, not the handshake. */
@Configuration
@EnableWebSocket
public class CcWebSocketConfig implements WebSocketConfigurer {

    private final CcSocketHandler handler;

    public CcWebSocketConfig(CcSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Same origins as the REST API's CORS settings; the token in the first frame is what authenticates.
        registry.addHandler(handler, "/ws/contact").setAllowedOriginPatterns("*");
    }
}
