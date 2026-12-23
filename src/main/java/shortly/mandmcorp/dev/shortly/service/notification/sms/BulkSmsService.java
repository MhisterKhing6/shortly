package shortly.mandmcorp.dev.shortly.service.notification.sms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.config.MNotifyConfig;
import shortly.mandmcorp.dev.shortly.dto.request.BulkSmsRequest;
import shortly.mandmcorp.dev.shortly.dto.response.BulkSmsResponse;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/**
 * Sends one plain (non-OTP) SMS to many numbers through MNotify's quick SMS API and returns
 * MNotify's answer. Unlike {@code SMSNotification} this is synchronous, so the caller learns
 * whether MNotify accepted the message.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BulkSmsService {

    /** + followed by a country code and subscriber number (E.164: at most 15 digits). */
    private static final Pattern INTERNATIONAL = Pattern.compile("^\\+[1-9]\\d{7,14}$");
    /** Ghana numbers are +233 followed by exactly 9 digits. */
    private static final Pattern GHANA = Pattern.compile("^\\+233\\d{9}$");

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_MAP =
            new ParameterizedTypeReference<>() {};

    private final MNotifyConfig mNotifyConfig;
    private final WebClient webClient;

    /**
     * One plain text to one number, sent now (not @Async), for messages whose step records whether it went out
     * (return to sender, RETURNS_BACKEND_SPEC 8). True when MNotify accepted it; never throws. No role check:
     * the caller's own endpoint decides who may trigger it.
     */
    public boolean sendText(String phoneNumber, String message) {
        String to = normalise(phoneNumber);
        if (to == null || message == null || message.isBlank()) return false;
        Map<String, Object> body = new HashMap<>();
        body.put("recipient", List.of(to));
        body.put("sender", mNotifyConfig.getSender());
        body.put("message", message.trim());
        body.put("is_schedule", false);
        body.put("schedule_date", "");
        try {
            Map<String, Object> provider = webClient.post()
                    .uri(mNotifyConfig.getBaseUrl() + "/quick?key=" + mNotifyConfig.getAccessKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JSON_MAP)
                    .block(java.time.Duration.ofSeconds(20));
            boolean ok = provider != null && "success".equalsIgnoreCase(str(provider.get("status")));
            if (!ok) log.warn("MNotify did not accept a text: {}", provider);
            return ok;
        } catch (Exception e) {
            log.warn("Text to the SMS provider failed: {}", e.getMessage());
            return false;
        }
    }

    @PreAuthorize("hasRole('ADMIN') or hasRole('MANAGER') or hasRole('CALLCENTER')")
    public BulkSmsResponse send(BulkSmsRequest request) {
        String message = request.getMessage().trim();

        Set<String> recipients = new LinkedHashSet<>();
        List<String> invalid = new ArrayList<>();
        int duplicates = 0;
        for (String raw : request.getPhoneNumbers()) {
            String normalised = normalise(raw);
            if (normalised == null) {
                invalid.add(raw);
            } else if (!recipients.add(normalised)) {
                duplicates++;
            }
        }
        if (recipients.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "None of the phone numbers is valid. Use the country code, e.g. +233241234567");
        }

        Map<String, Object> body = new HashMap<>();
        body.put("recipient", new ArrayList<>(recipients));
        body.put("sender", mNotifyConfig.getSender());
        body.put("message", message);
        body.put("is_schedule", false);
        body.put("schedule_date", "");

        String uri = mNotifyConfig.getBaseUrl() + "/quick?key=" + mNotifyConfig.getAccessKey();
        log.info("Bulk SMS to {} recipient(s) ({} invalid, {} duplicate)", recipients.size(), invalid.size(), duplicates);

        Map<String, Object> provider;
        try {
            provider = webClient.post()
                    .uri(uri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JSON_MAP)
                    .block(java.time.Duration.ofSeconds(30));
        } catch (WebClientResponseException e) {
            // MNotify answers errors (bad key, no credit, bad sender) with a 4xx JSON body.
            log.warn("MNotify rejected bulk SMS: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            provider = e.getResponseBodyAs(JSON_MAP);
            if (provider == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "SMS provider rejected the request (HTTP " + e.getStatusCode().value() + ")");
            }
        } catch (Exception e) {
            log.error("Bulk SMS failed to reach MNotify", e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not reach the SMS provider. Try again.");
        }
        if (provider == null) provider = Map.of();

        BulkSmsResponse.BulkSmsResponseBuilder out = BulkSmsResponse.builder()
                .recipients(new ArrayList<>(recipients))
                .invalidNumbers(invalid)
                .duplicatesRemoved(duplicates)
                .providerStatus(str(provider.get("status")))
                .providerCode(str(provider.get("code")))
                .providerMessage(str(provider.get("message")))
                .accepted("success".equalsIgnoreCase(str(provider.get("status"))));

        if (provider.get("summary") instanceof Map<?, ?> summary) {
            out.totalSent(intOrNull(summary.get("total_sent")))
               .totalRejected(intOrNull(summary.get("total_rejected")))
               .creditUsed(numOrNull(summary.get("credit_used")))
               .creditLeft(numOrNull(summary.get("credit_left")));
            if (summary.get("numbers_sent") instanceof List<?> sent) {
                out.numbersSent(sent.stream().map(String::valueOf).toList());
            }
        }
        return out.build();
    }

    /** Returns the number as +<country code><number>, or null if it can't be one. */
    static String normalise(String raw) {
        String p = PhoneNumberUtils.normalizeGhana(raw);
        if (p == null || !INTERNATIONAL.matcher(p).matches()) return null;
        if (p.startsWith("+233") && !GHANA.matcher(p).matches()) return null;
        return p;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Number numOrNull(Object o) {
        if (o instanceof Number n) return n;
        if (o == null) return null;
        try { return Double.valueOf(String.valueOf(o)); } catch (NumberFormatException e) { return null; }
    }

    private static Integer intOrNull(Object o) {
        Number n = numOrNull(o);
        return n == null ? null : n.intValue();
    }
}
