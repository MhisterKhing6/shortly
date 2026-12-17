package shortly.mandmcorp.dev.shortly.service.cc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;

/**
 * Satisfaction replies by SMS: the newest resolved ticket for the number, asked in the last 7 days and not yet
 * answered, gets the score. The parameter names of the SMS provider's notification are a guess (from/phone/sender,
 * text/message/body): confirm them with the provider.
 */
@Service
@Slf4j
public class CcSmsInbound {

    static final Pattern SCORE = Pattern.compile("^\\D*([1-5])\\b\\s*(.*)$", Pattern.DOTALL);

    private final MongoTemplate mongo;
    private final CcTicketService tickets;
    private final String secret;

    public CcSmsInbound(CcCore core, CcTicketService tickets, @Value("${shortly.cc.sms-inbound-secret:}") String secret) {
        this.mongo = core.mongo();
        this.tickets = tickets;
        this.secret = secret;
    }

    public boolean verify(String given) {
        return secret.length() >= 24 && given != null
                && MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }

    public boolean handle(Map<String, String> p) {
        String from = first(p, "from", "phone", "sender", "msisdn");
        String text = first(p, "text", "message", "body", "msg");
        if (from == null || text == null || !CcRules.validGhanaPhone(from)) return false;
        Matcher m = SCORE.matcher(text.trim());
        if (!m.matches()) return false;
        long since = System.currentTimeMillis() - 7 * CcRules.DAY;
        CcTicket t = mongo.findOne(new Query(Criteria.where("phone").in(CcRules.phoneVariants(from)).and("csat").is(null)
                .and("csatSentAt").gte(since).and("status").in(TicketStatus.RESOLVED, TicketStatus.CLOSED))
                .with(Sort.by(Sort.Direction.DESC, "csatSentAt")), CcTicket.class);
        if (t == null) return false;
        try {
            tickets.recordCsat(t, Integer.parseInt(m.group(1)), m.group(2), "Customer (SMS)");
            return true;
        } catch (RuntimeException e) {
            log.info("Couldn't record SMS satisfaction reply for ticket {}: {}", t.getRef(), e.getMessage());
            return false;
        }
    }

    private static String first(Map<String, String> p, String... keys) {
        for (String k : keys) {
            String v = p.get(k);
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }
}
