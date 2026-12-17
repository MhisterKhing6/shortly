package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.Counter;
import shortly.mandmcorp.dev.shortly.model.CustomerAccess;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgentStatusLog;
import shortly.mandmcorp.dev.shortly.model.cc.CcArticle;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentMode;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.ArticleKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcInteraction;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTemplate;
import shortly.mandmcorp.dev.shortly.service.customer.CustomerLinkService;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationInterface;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationRequestTemplate;

/** Shared contact-centre plumbing: settings, stations, agents, sequences, templates, system SMS. */
@Service
@Slf4j
public class CcCore {

    public static final String SYSTEM_ID = "system";
    public static final String SYSTEM_NAME = "ParcelFlow";

    private final MongoTemplate mongo;
    private final TransactionTemplate tx;
    private final NotificationInterface sms;
    private final CustomerLinkService links;
    private final CcEvents events;

    public CcCore(MongoTemplate mongo, TransactionTemplate tx, @Qualifier("smsNotification") NotificationInterface sms,
                  CustomerLinkService links, CcEvents events) {
        this.mongo = mongo;
        this.tx = tx;
        this.sms = sms;
        this.links = links;
        this.events = events;
    }

    public MongoTemplate mongo() { return mongo; }
    public CcEvents events() { return events; }

    public <T> T inTransaction(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    /** Runs after the surrounding transaction commits, or now when there is none (SMS after commit, spec 8). */
    public void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { safely(r); }
            });
        } else {
            safely(r);
        }
    }

    private static void safely(Runnable r) {
        try { r.run(); } catch (RuntimeException e) { log.warn("Contact centre follow-up failed: {}", e.getMessage()); }
    }

    // ---------------- Settings ----------------

    public CcSettings settings(String companyId) {
        CcSettings s = mongo.findById(key(companyId), CcSettings.class);
        CcSettings out = CcRules.withDefaults(s);
        out.setCompanyId(key(companyId));
        return out;
    }

    public static String key(String companyId) {
        return companyId == null ? "_legacy" : companyId;
    }

    // ---------------- Stations, people ----------------

    public Office office(String officeId) {
        return officeId == null ? null : mongo.findById(officeId, Office.class);
    }

    public String officeName(String officeId) {
        Office o = office(officeId);
        return o == null ? null : o.getName();
    }

    public User user(String userId) {
        return userId == null ? null : mongo.findById(userId, User.class);
    }

    public Parcel parcel(String parcelId) {
        return parcelId == null ? null : mongo.findById(parcelId, Parcel.class);
    }

    public List<User> users(String companyId, UserRole role, String officeId) {
        Criteria c = Criteria.where("role").is(role).and("companyId").is(companyId);
        if (officeId != null) c = c.and("officeIds").is(officeId);
        return mongo.find(new Query(c), User.class);
    }

    /** Station managers, or HQ admins when officeId is null. */
    public List<User> supervisorsToTell(String companyId, String officeId) {
        List<User> out = new ArrayList<>();
        if (officeId != null) out.addAll(users(companyId, UserRole.MANAGER, officeId));
        if (out.isEmpty()) out.addAll(users(companyId, UserRole.ADMIN, null));
        return out;
    }

    /** "Push or SMS, whichever is in place": staff alerts go by SMS. */
    public void tellStaff(List<User> people, String text) {
        afterCommit(() -> {
            for (User u : people) if (u.getPhoneNumber() != null) send(u.getPhoneNumber(), text);
        });
    }

    // ---------------- Agents ----------------

    public CcAgent agent(User u) {
        CcAgent a = mongo.findById(u.getUserId(), CcAgent.class);
        if (a != null) {
            boolean changed = false;
            if (!Objects.equals(a.getName(), u.getName())) { a.setName(u.getName()); changed = true; }
            String office = CcAccess.officeOf(u);
            if (!Objects.equals(a.getOfficeId(), office)) { a.setOfficeId(office); changed = true; }
            if (changed) mongo.save(a);
            return a;
        }
        a = CcAgent.builder().agentId(u.getUserId()).companyId(u.getCompanyId()).name(u.getName()).officeId(CcAccess.officeOf(u))
                .status(AgentStatus.OFFLINE).since(System.currentTimeMillis())
                .device(CcAgent.Device.builder().mode(AgentMode.BROWSER).build()).build();
        try {
            mongo.insert(a);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            a = mongo.findById(u.getUserId(), CcAgent.class);
        }
        return a;
    }

    /** Only agents (CALLCENTER) have a live status; managers and admins who call have none. */
    public CcAgent agentOrNull(User u) {
        return CcAccess.isAgent(u) ? agent(u) : null;
    }

    public CcAgent setStatus(String agentId, AgentStatus to, String note, String byName, Update extra) {
        CcAgent before = mongo.findById(agentId, CcAgent.class);
        if (before == null) return null;
        long now = System.currentTimeMillis();
        Update u = extra == null ? new Update() : extra;
        u.set("statusNote", note);
        if (before.getStatus() != to) u.set("status", to).set("since", now);
        CcAgent after = mongo.findAndModify(new Query(Criteria.where("_id").is(agentId)), u,
                FindAndModifyOptions.options().returnNew(true), CcAgent.class);
        if (before.getStatus() != to) {
            mongo.insert(CcAgentStatusLog.builder().companyId(before.getCompanyId()).agentId(agentId).officeId(before.getOfficeId())
                    .from(before.getStatus()).to(to).at(now).note(note).byName(byName).build());
        }
        if (after != null) publishAgent(after);
        if (after != null && to == AgentStatus.AVAILABLE && before.getStatus() != to && onAvailable != null) {
            java.util.function.Consumer<CcAgent> l = onAvailable;
            afterCommit(() -> l.accept(after));
        }
        return after;
    }

    /** Set by call routing: offers a waiting call to an agent who has just become free. */
    private volatile java.util.function.Consumer<CcAgent> onAvailable;

    public void onAgentAvailable(java.util.function.Consumer<CcAgent> listener) {
        this.onAvailable = listener;
    }

    public void publishAgent(CcAgent a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentId", a.getAgentId());
        m.put("status", a.getStatus());
        m.put("since", a.getSince());
        m.put("note", a.getStatusNote());
        afterCommit(() -> events.agentUpdated(a.getCompanyId(), a.getOfficeId(), m));
    }

    // ---------------- Sequences ----------------

    public long nextSeq(String name, String companyId, long start) {
        String id = "cc_" + name + "_" + key(companyId);
        Counter c = mongo.findAndModify(new Query(Criteria.where("_id").is(id)), new Update().inc("seq", 1),
                FindAndModifyOptions.options().upsert(true).returnNew(true), Counter.class);
        long seq = c == null ? 1 : c.getSeq();
        return start + seq;
    }

    // ---------------- Templates and system SMS ----------------

    public List<CcTemplate> templates(String companyId) {
        seed(companyId);
        return mongo.find(new Query(Criteria.where("companyId").is(companyId)).with(Sort.by("name")), CcTemplate.class);
    }

    public CcTemplate template(String companyId, String id) {
        seed(companyId);
        return mongo.findById(key(companyId) + ":" + id, CcTemplate.class);
    }

    /** Values every system message can use; callers add their own. */
    public Map<String, String> values(Parcel parcel, String officeId, String customerName) {
        Map<String, String> v = new HashMap<>();
        String first = firstName(customerName != null ? customerName : parcel == null ? null : parcel.getReceiverName());
        if (first != null) v.put("customerName", first);
        if (parcel != null) v.put("parcelId", parcel.getParcelId());
        Office o = office(officeId != null ? officeId : parcel == null ? null : parcel.getOfficeId());
        if (o != null) {
            v.put("stationName", o.getName());
            if (o.getPhoneNumber() != null) v.put("stationPhone", o.getPhoneNumber());
        }
        if (parcel != null) {
            String link = customerLink(parcel.getRecieverPhoneNumber());
            if (link != null) { v.put("trackingLink", link); v.put("locationLink", link); }
        }
        return v;
    }

    public String customerLink(String phone) {
        try {
            String token = links.issue(CustomerAccess.LINK, phone, 14L * 24 * 3_600_000L);
            return token == null ? null : links.frontendBase() + "/receive?t=" + token;
        } catch (RuntimeException e) {
            log.warn("Could not create a customer link: {}", e.getMessage());
            return null;
        }
    }

    public record Sent(String interactionId, String text) {}

    /**
     * Sends a system template by SMS (after commit) and logs it as an interaction from "ParcelFlow".
     * Returns null when the template is missing or the phone is empty.
     */
    public Sent sendSystem(String companyId, String templateId, String phone, Map<String, String> values,
                           String parcelId, String ticketId, String taskId, String officeId, String customerName) {
        if (CcRules.blank(phone)) return null;
        CcTemplate t = template(companyId, templateId);
        if (t == null) return null;
        String body = CcRules.fill(t.getBody(), values);
        long now = System.currentTimeMillis();
        CcInteraction i = mongo.insert(CcInteraction.builder().companyId(companyId).direction(Direction.OUTBOUND).channel(Channel.SMS)
                .taskId(taskId).ticketId(ticketId).parcelId(parcelId).phone(CcRules.normPhone(phone)).customerName(customerName)
                .officeId(officeId).agentId(SYSTEM_ID).agentName(SYSTEM_NAME).startedAt(now).endedAt(now)
                .messageBody(body).templateId(templateId).reached(false).build());
        afterCommit(() -> send(phone, body));
        return new Sent(i.getId(), t.getName() + " SMS sent");
    }

    public void send(String phone, String body) {
        try {
            sms.send(NotificationRequestTemplate.builder().to(phone).body(body).build());
        } catch (RuntimeException e) {
            log.warn("Contact centre SMS to {} failed: {}", CcRules.maskPhone(phone), e.getMessage());
        }
    }

    public static String firstName(String name) {
        if (name == null || name.isBlank()) return null;
        return name.trim().split("\\s+")[0];
    }

    // ---------------- Seed data ----------------

    /** Seeds templates, scripts, answers and policies the first time a company uses the contact centre. */
    public void seed(String companyId) {
        String k = key(companyId);
        if (mongo.exists(new Query(Criteria.where("_id").is(k + ":tpl-missed")), CcTemplate.class)) {
            if (!mongo.exists(new Query(Criteria.where("_id").is(k + ":tpl-missed-inbound")), CcTemplate.class)) insertTemplates(companyId, true);
            return;
        }
        insertTemplates(companyId, false);
        if (!mongo.exists(new Query(Criteria.where("companyId").is(companyId)), CcArticle.class)) insertArticles(companyId);
    }

    private void insertTemplates(String companyId, boolean onlyMissing) {
        long now = System.currentTimeMillis();
        List<String[]> t = List.of(
                new String[] { "tpl-missed", "Missed call", "Hello {{customerName}}, we tried to call you about your parcel {{parcelId}} from {{stationName}}. We'll try again, or call us on {{stationPhone}}. {{trackingLink}}", "FAILED_DELIVERY,PRE_DELIVERY,ADDRESS_FIX" },
                new String[] { "tpl-confirm", "Delivery confirmed", "Hello {{customerName}}, your parcel {{parcelId}} will be delivered on {{date}}. Track it here: {{trackingLink}}", "PRE_DELIVERY,FAILED_DELIVERY" },
                new String[] { "tpl-pickup", "Pickup at station", "Hello {{customerName}}, your parcel {{parcelId}} is waiting for you at {{stationName}}. Bring your ID. Questions: {{stationPhone}}", "PRE_DELIVERY,STORAGE_REMINDER" },
                new String[] { "tpl-location", "Location link", "Hello {{customerName}}, please share your delivery location for parcel {{parcelId}} here: {{locationLink}}", "ADDRESS_FIX,PRE_DELIVERY" },
                new String[] { "tpl-storage", "Uncollected reminder", "Hello {{customerName}}, your parcel {{parcelId}} is still at {{stationName}}. Please collect it soon. Questions: {{stationPhone}}", "STORAGE_REMINDER" },
                new String[] { "tpl-ticket", "Complaint opened", "Hello {{customerName}}, we've logged your complaint as {{ticketRef}}. We'll get back to you. Thank you for your patience.", "TICKET" },
                new String[] { "tpl-csat", "Satisfaction survey", "Hello {{customerName}}, your complaint {{ticketRef}} is resolved. How did we do? Reply 1 (poor) to 5 (excellent).", "TICKET" },
                new String[] { "tpl-missed-inbound", "Missed incoming call", "We missed your call to {{stationName}}. We'll call you back after {{date}}.", "CALLBACK" });
        for (String[] r : t) {
            String doc = key(companyId) + ":" + r[0];
            if (onlyMissing && mongo.exists(new Query(Criteria.where("_id").is(doc)), CcTemplate.class)) continue;
            try {
                mongo.insert(CcTemplate.builder().docId(doc).companyId(companyId).id(r[0]).name(r[1]).channel(Channel.SMS)
                        .body(r[2]).useFor(List.of(r[3].split(","))).system(true).updatedAt(now).updatedByName(SYSTEM_NAME).build());
            } catch (org.springframework.dao.DuplicateKeyException ignored) { }
        }
    }

    private void insertArticles(String companyId) {
        long now = System.currentTimeMillis();
        List<CcArticle> a = List.of(
                art(companyId, ArticleKind.SCRIPT, "Failed delivery call", "1. Greet: \"Hello, this is {your name} from M&M about your parcel.\"\n2. Confirm you're speaking to the receiver (name and the last digits of the phone).\n3. Explain the rider couldn't deliver and why.\n4. Offer a new date, station pickup, or an address/pin update.\n5. Confirm what was agreed and that they'll get an SMS.", List.of("delivery", "failed", "rider"), List.of("FAILED_DELIVERY")),
                art(companyId, ArticleKind.SCRIPT, "Before delivery", "1. Greet and confirm identity.\n2. Tell them a parcel from {sender} is at the station.\n3. Ask: home delivery or pickup? For delivery, confirm the date, address and a landmark, and ask for a map pin.\n4. Mention any amount to pay on delivery.\n5. Close: they'll get an SMS with the details.", List.of("pre-delivery", "confirm"), List.of("PRE_DELIVERY")),
                art(companyId, ArticleKind.SCRIPT, "Complaint call", "1. Greet and confirm identity.\n2. Listen, then repeat the problem back.\n3. Apologise for the trouble, without blaming anyone.\n4. Say what happens next and by when.\n5. Give the ticket reference.", List.of("complaint", "ticket"), List.of("TICKET", "CALLBACK")),
                art(companyId, ArticleKind.SCRIPT, "After delivery", "1. Greet and confirm identity.\n2. Ask whether they received the parcel in good condition.\n3. If not, open a complaint.\n4. Thank them.", List.of("follow-up"), List.of("FOLLOW_UP")),
                art(companyId, ArticleKind.SCRIPT, "Uncollected parcel", "1. Greet and confirm identity.\n2. Remind them the parcel is at the station and storage charges may apply.\n3. Ask when they'll collect, or offer home delivery.", List.of("storage", "collect"), List.of("STORAGE_REMINDER")),
                art(companyId, ArticleKind.ANSWER, "Where is my parcel?", "Look the customer up by phone. Read the parcel's latest status and station. If it's with a rider today, say it's out for delivery. Never give the rider's personal number.", List.of("tracking", "where"), null),
                art(companyId, ArticleKind.ANSWER, "Storage charges", "Parcels left at a station past the free period are charged storage. The station can tell the exact amount at pickup.", List.of("storage", "charges", "fees"), null),
                art(companyId, ArticleKind.POLICY, "Identity check", "Before giving any parcel details, confirm the customer's name and the last 3 digits of the phone number on the parcel. If they can't, give only general information.", List.of("privacy", "identity"), null),
                art(companyId, ArticleKind.POLICY, "Refunds and compensation", "Only a supervisor can approve a refund or compensation. Record the amount on the ticket.", List.of("refund", "compensation"), null));
        for (CcArticle x : a) { x.setUpdatedAt(now); mongo.insert(x); }
    }

    private static CcArticle art(String companyId, ArticleKind kind, String title, String body, List<String> tags, List<String> forKinds) {
        return CcArticle.builder().companyId(companyId).kind(kind).title(title).body(body).tags(tags).forKinds(forKinds)
                .updatedByName(SYSTEM_NAME).build();
    }
}
