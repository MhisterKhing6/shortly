package shortly.mandmcorp.dev.shortly.service.notification.push;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import lombok.extern.slf4j.Slf4j;

/**
 * Sends push notifications through Firebase Cloud Messaging HTTP v1 with a service-account key
 * (FIREBASE_SERVICE_ACCOUNT_JSON: the key JSON itself, base64 of it, or a file path). Without a key,
 * {@link #enabled()} is false and callers fall back to SMS.
 */
@Service
@Slf4j
public class FcmPushService {

    public enum Result { SENT, INVALID_TOKEN, FAILED }

    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

    private final WebClient webClient;
    private final ObjectMapper json = new ObjectMapper();

    private String projectId;
    private String clientEmail;
    private String tokenUri;
    private PrivateKey privateKey;

    private String accessToken;
    private long accessTokenExpiresAt;

    public FcmPushService(WebClient webClient, @Value("${firebase.service-account:}") String serviceAccount) {
        this.webClient = webClient;
        load(serviceAccount);
    }

    private void load(String raw) {
        if (raw == null || raw.isBlank()) {
            log.info("Push notifications off: FIREBASE_SERVICE_ACCOUNT_JSON is not set (SMS is used instead)");
            return;
        }
        try {
            String text = raw.trim();
            if (!text.startsWith("{")) {
                Path p = Path.of(text);
                text = Files.exists(p) ? Files.readString(p) : new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8);
            }
            JsonNode node = json.readTree(text);
            projectId = node.path("project_id").asText(null);
            clientEmail = node.path("client_email").asText(null);
            tokenUri = node.path("token_uri").asText("https://oauth2.googleapis.com/token");
            String pem = node.path("private_key").asText("")
                    .replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
            privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            log.info("Push notifications on for Firebase project {}", projectId);
        } catch (Exception e) {
            log.error("Push notifications off: could not read the Firebase service account: {}", e.getMessage());
            privateKey = null;
        }
    }

    public boolean enabled() {
        return privateKey != null && projectId != null && clientEmail != null;
    }

    public Result send(String deviceToken, String title, String body, Map<String, String> data) {
        if (!enabled()) return Result.FAILED;
        Map<String, Object> message = Map.of("message", Map.of(
                "token", deviceToken,
                "notification", Map.of("title", title, "body", body),
                "data", data == null ? Map.of() : data,
                "android", Map.of("priority", "high")));
        try {
            webClient.post()
                    .uri("https://fcm.googleapis.com/v1/projects/" + projectId + "/messages:send")
                    .headers(h -> h.setBearerAuth(accessToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(message)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));
            return Result.SENT;
        } catch (WebClientResponseException e) {
            String resp = e.getResponseBodyAsString();
            if (e.getStatusCode().value() == 404 || resp.contains("UNREGISTERED")
                    || (e.getStatusCode().value() == 400 && resp.contains("registration token"))) {
                return Result.INVALID_TOKEN;
            }
            if (e.getStatusCode().value() == 401) accessToken = null;
            log.warn("Push failed ({}): {}", e.getStatusCode().value(), resp);
            return Result.FAILED;
        } catch (Exception e) {
            log.warn("Push failed: {}", e.getMessage());
            return Result.FAILED;
        }
    }

    private synchronized String accessToken() {
        long now = System.currentTimeMillis();
        if (accessToken != null && now < accessTokenExpiresAt - 60_000) return accessToken;
        String assertion = Jwts.builder()
                .setIssuer(clientEmail)
                .setAudience(tokenUri)
                .claim("scope", SCOPE)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + 3_600_000))
                .signWith(privateKey, SignatureAlgorithm.RS256)
                .compact();
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.put("grant_type", List.of("urn:ietf:params:oauth:grant-type:jwt-bearer"));
        form.put("assertion", List.of(assertion));
        String raw = webClient.post().uri(tokenUri)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData(form))
                .retrieve().bodyToMono(String.class).block(Duration.ofSeconds(15));
        JsonNode resp;
        try {
            resp = raw == null ? null : json.readTree(raw);
        } catch (Exception e) {
            resp = null;
        }
        accessToken = resp == null ? null : resp.path("access_token").asText(null);
        accessTokenExpiresAt = now + (resp == null ? 0 : resp.path("expires_in").asLong(3600)) * 1000;
        return accessToken;
    }
}
