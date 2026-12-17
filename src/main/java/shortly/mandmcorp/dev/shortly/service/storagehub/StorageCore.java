package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.security.SecureRandom;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.Counter;
import shortly.mandmcorp.dev.shortly.model.storage.StorageAudit;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCustomer;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.EventType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PaymentMethod;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEvent;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePayment;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationInterface;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationRequestTemplate;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;

/** Shared Storage Hub operations: sequences, tokens, audit, custody events, scoped lookups, fees and views. */
@Service
@Slf4j
public class StorageCore {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private final MongoTemplate mongo;
    private final TransactionTemplate tx;
    private final NotificationInterface sms;
    private final StoragePhotoService photos;

    @Value("${app.frontend-base-url:}")
    private String webOrigin;

    public StorageCore(MongoTemplate mongo, TransactionTemplate tx, @Qualifier("smsNotification") NotificationInterface sms,
                       StoragePhotoService photos) {
        this.mongo = mongo;
        this.tx = tx;
        this.sms = sms;
        this.photos = photos;
    }

    public MongoTemplate mongo() { return mongo; }

    public StoragePhotoService photos() { return photos; }

    /** Runs the work in a Mongo transaction (needs a replica set; Atlas is one). */
    public <T> T inTransaction(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    // ---------------- Ids, tokens, sequences ----------------

    public static String token(String prefix, int length) {
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < length; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    public static String sixDigits() {
        return String.format("%06d", RANDOM.nextInt(1_000_000));
    }

    public long nextSeq(String name, String companyId) {
        Counter c = mongo.findAndModify(new Query(Criteria.where("_id").is("storage_" + name + "_" + companyId)),
                new Update().inc("seq", 1), FindAndModifyOptions.options().upsert(true).returnNew(true), Counter.class);
        return c == null ? 1 : c.getSeq();
    }

    public String webLink(String path) {
        String base = webOrigin == null ? "" : webOrigin.trim();
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + path;
    }

    // ---------------- Audit and events ----------------

    public static String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a)) return null;
        String fwd = a.getRequest().getHeader("X-Forwarded-For");
        if (fwd != null && !fwd.isBlank()) return fwd.split(",")[0].trim();
        return a.getRequest().getRemoteAddr();
    }

    public void audit(Caller c, String action, String target, String detail, String facilityId) {
        mongo.insert(StorageAudit.builder()
                .companyId(c.companyId()).facilityId(facilityId).at(System.currentTimeMillis())
                .actorId(c.id()).actorName(c.name()).action(action).target(target).detail(detail).ip(clientIp())
                .build());
    }

    public StorageEvent event(Caller c, StorageItem item, EventType type, String note) {
        return event(c, item, type, null, null, null, null, note, null);
    }

    /** Appends a custody event. Events are only ever inserted, never updated or deleted (BR-08). */
    public StorageEvent event(Caller c, StorageItem item, EventType type, String fromLocationId, String toLocationId,
                              ItemStatus fromStatus, ItemStatus toStatus, String note, String correctsEventId) {
        return mongo.insert(StorageEvent.builder()
                .companyId(item.getCompanyId()).facilityId(item.getFacilityId())
                .itemId(item.getId()).itemRef(item.getRef()).bookingId(item.getBookingId())
                .type(type).at(System.currentTimeMillis()).byId(c.id()).byName(c.name())
                .fromLocationId(fromLocationId).toLocationId(toLocationId).fromStatus(fromStatus).toStatus(toStatus)
                .note(note).correctsEventId(correctsEventId)
                .build());
    }

    // ---------------- SMS ----------------

    public void sms(String phone, String text) {
        if (phone == null || phone.isBlank()) return;
        try {
            sms.send(NotificationRequestTemplate.builder().to(phone).body(text).build());
        } catch (RuntimeException e) {
            log.warn("Storage SMS to {} failed: {}", StorageRules.maskPhone(phone), e.getMessage());
        }
    }

    // ---------------- Scoped lookups ----------------

    public static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, what + " not found");
    }

    public static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    public static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    /** A record of the caller's company (404 otherwise, so other companies' ids reveal nothing). */
    public <T> T find(Caller c, String id, Class<T> type, String what) {
        if (id == null) throw notFound(what);
        T t = mongo.findOne(new Query(Criteria.where("_id").is(id).and("companyId").is(c.companyId())), type);
        if (t == null) throw notFound(what);
        return t;
    }

    public StorageFacility facility(Caller c, String id) {
        StorageFacility f = find(c, id, StorageFacility.class, "Facility");
        StorageAccess.requireFacility(c, f.getId());
        return f;
    }

    public StorageBooking booking(Caller c, String id) {
        StorageBooking b = find(c, id, StorageBooking.class, "Booking");
        StorageAccess.requireFacility(c, b.getFacilityId());
        return b;
    }

    public StorageItem item(Caller c, String id) {
        StorageItem i = find(c, id, StorageItem.class, "Item");
        StorageAccess.requireFacility(c, i.getFacilityId());
        return i;
    }

    public StorageLocation location(Caller c, String id) {
        StorageLocation l = find(c, id, StorageLocation.class, "Location");
        StorageAccess.requireFacility(c, l.getFacilityId());
        return l;
    }

    public StorageFacility facilityById(String id) {
        return id == null ? null : mongo.findById(id, StorageFacility.class);
    }

    public static StoragePolicy policy(StorageFacility f) {
        return f == null || f.getPolicy() == null ? StorageRules.defaultPolicy() : f.getPolicy();
    }

    public static ZoneId zone(StorageFacility f) {
        try {
            return f == null || f.getTimezone() == null ? StorageRules.DEFAULT_ZONE : ZoneId.of(f.getTimezone());
        } catch (Exception e) {
            return StorageRules.DEFAULT_ZONE;
        }
    }

    public List<StorageItem> itemsOf(String bookingId) {
        return mongo.find(new Query(Criteria.where("bookingId").is(bookingId)).with(org.springframework.data.domain.Sort.by("number")), StorageItem.class);
    }

    public List<StoragePayment> paymentsOf(String bookingId) {
        return mongo.find(new Query(Criteria.where("bookingId").is(bookingId)).with(org.springframework.data.domain.Sort.by("at")), StoragePayment.class);
    }

    /** Held items at a location now. */
    public int heldAt(String locationId) {
        return (int) mongo.count(new Query(Criteria.where("locationId").is(locationId).and("status").in(StorageRules.HELD)), StorageItem.class);
    }

    // ---------------- Booking status and money ----------------

    /** Re-derives the booking's status and counts from its items (bookingStatusOf); never set by hand. */
    public StorageBooking refreshBooking(StorageBooking b) {
        List<StorageItem> items = itemsOf(b.getId());
        BookingStatus status = StorageRules.bookingStatusOf(b.getCancelledAt() != null, items.stream().map(StorageItem::getStatus).toList());
        Update u = new Update()
                .set("status", status)
                .set("itemCount", items.size())
                .set("heldCount", (int) items.stream().filter(i -> StorageRules.HELD.contains(i.getStatus())).count())
                .set("releasedCount", (int) items.stream().filter(i -> i.getStatus() == ItemStatus.RELEASED).count())
                .set("updatedAt", System.currentTimeMillis());
        if (status == BookingStatus.CLOSED && b.getClosedAt() == null) u.set("closedAt", System.currentTimeMillis());
        if (status != BookingStatus.CLOSED) u.unset("closedAt");
        mongo.updateFirst(new Query(Criteria.where("_id").is(b.getId())), u, StorageBooking.class);
        return mongo.findById(b.getId(), StorageBooking.class);
    }

    public record Money(double baseFee, double lateFee, double feesDue, double paid) {
        public boolean settled() { return paid + 0.005 >= feesDue; }
        public double balance() { return StorageRules.round2(Math.max(0, feesDue - paid)); }
    }

    public static Money money(StorageBooking b, List<StorageItem> items, List<StoragePayment> payments, StorageFacility f, long now) {
        if (b.getCancelledAt() != null) return new Money(0, 0, 0, paidOf(payments));
        List<Long> ends = new ArrayList<>();
        for (StorageItem i : items) {
            if (i.getStatus() == ItemStatus.DECLINED || i.getStatus() == ItemStatus.EXPECTED) continue;
            ends.add(i.getStatus() == ItemStatus.RELEASED ? i.getReleasedAt() : null);
        }
        double late = StorageRules.lateFeeOf(policy(f), b.getDueAt(), ends, now, zone(f));
        return new Money(b.getBaseFee(), late, StorageRules.round2(b.getBaseFee() + late), paidOf(payments));
    }

    /** Money received: payments and waivers count, refunds count negative. */
    public static double paidOf(List<StoragePayment> payments) {
        double sum = 0;
        for (StoragePayment p : payments) sum += p.getMethod() == PaymentMethod.REFUND ? -p.getAmount() : p.getAmount();
        return StorageRules.round2(sum);
    }

    // ---------------- Views ----------------

    public StorageCustomer customerView(Caller c, String customerId) {
        StorageCustomer cu = customerId == null ? null : mongo.findById(customerId, StorageCustomer.class);
        return cu == null ? null : mask(c, cu);
    }

    public static StorageCustomer mask(Caller c, StorageCustomer cu) {
        if (c != null && c.canSeeContacts()) return cu;
        return cu.toBuilder()
                .phone(StorageRules.maskPhone(cu.getPhone()))
                .email(StorageRules.maskEmail(cu.getEmail()))
                .studentId(StorageRules.maskStudentId(cu.getStudentId()))
                .build();
    }

    /** Bookings with customer, fees and due state filled in (items and payments read in one go). */
    public List<StorageBooking> bookingViews(Caller c, List<StorageBooking> bookings) {
        if (bookings.isEmpty()) return bookings;
        List<String> ids = bookings.stream().map(StorageBooking::getId).toList();
        Map<String, List<StorageItem>> items = mongo.find(new Query(Criteria.where("bookingId").in(ids)), StorageItem.class)
                .stream().collect(Collectors.groupingBy(StorageItem::getBookingId));
        Map<String, List<StoragePayment>> pays = mongo.find(new Query(Criteria.where("bookingId").in(ids)), StoragePayment.class)
                .stream().collect(Collectors.groupingBy(StoragePayment::getBookingId));
        Map<String, StorageCustomer> customers = new HashMap<>();
        mongo.find(new Query(Criteria.where("_id").in(bookings.stream().map(StorageBooking::getCustomerId).filter(Objects::nonNull).distinct().toList())),
                StorageCustomer.class).forEach(cu -> customers.put(cu.getId(), cu));
        Map<String, StorageFacility> facilities = new HashMap<>();
        long now = System.currentTimeMillis();
        for (StorageBooking b : bookings) {
            StorageFacility f = facilities.computeIfAbsent(b.getFacilityId(), this::facilityById);
            fill(c, b, items.getOrDefault(b.getId(), List.of()), pays.getOrDefault(b.getId(), List.of()),
                    customers.get(b.getCustomerId()), f, now);
        }
        return bookings;
    }

    public StorageBooking fill(Caller c, StorageBooking b, List<StorageItem> items, List<StoragePayment> payments,
                               StorageCustomer customer, StorageFacility f, long now) {
        Money m = money(b, items, payments, f, now);
        b.setLateFee(m.lateFee());
        b.setFeesDue(m.feesDue());
        b.setPaid(m.paid());
        boolean open = b.getStatus() == BookingStatus.ACTIVE || b.getStatus() == BookingStatus.PART_RELEASED;
        b.setDueState(open ? StorageRules.dueStateOf(b.getDueAt(), now, policy(f), zone(f)) : null);
        if (customer != null) b.setCustomer(mask(c, customer));
        return b;
    }

    /** Items with their location path, due date and signed photo links. */
    public List<StorageItem> itemViews(Collection<StorageItem> items) {
        if (items.isEmpty()) return new ArrayList<>(items);
        Map<String, StorageLocation> locs = locationsOf(items.stream().map(StorageItem::getFacilityId).distinct().toList());
        Map<String, Long> due = new HashMap<>();
        mongo.find(new Query(Criteria.where("_id").in(items.stream().map(StorageItem::getBookingId).distinct().toList())), StorageBooking.class)
                .forEach(b -> due.put(b.getId(), b.getDueAt()));
        List<StorageItem> out = new ArrayList<>();
        for (StorageItem i : items) {
            i.setLocationPath(path(locs, i.getLocationId()));
            i.setDueAt(due.get(i.getBookingId()));
            photos.sign(i.getPhotos());
            out.add(i);
        }
        return out;
    }

    public StorageItem itemView(StorageItem i) {
        return itemViews(List.of(i)).get(0);
    }

    public Map<String, StorageLocation> locationsOf(List<String> facilityIds) {
        Map<String, StorageLocation> m = new HashMap<>();
        mongo.find(new Query(Criteria.where("facilityId").in(facilityIds)), StorageLocation.class).forEach(l -> m.put(l.getId(), l));
        return m;
    }

    /** "Zone A › Room A1 › Rack 2 › Shelf 3". */
    public static String path(Map<String, StorageLocation> locs, String locationId) {
        if (locationId == null) return null;
        List<String> parts = new ArrayList<>();
        String cur = locationId;
        int guard = 0;
        while (cur != null && guard++ < 10) {
            StorageLocation l = locs.get(cur);
            if (l == null) break;
            parts.add(0, l.getName());
            cur = l.getParentId();
        }
        return parts.isEmpty() ? null : String.join(" › ", parts);
    }

    /** The location and every location under it. */
    public static List<String> subtree(Map<String, StorageLocation> locs, Collection<String> roots) {
        List<String> out = new ArrayList<>(roots);
        for (int i = 0; i < out.size(); i++) {
            String id = out.get(i);
            for (StorageLocation l : locs.values()) if (id.equals(l.getParentId()) && !out.contains(l.getId())) out.add(l.getId());
        }
        return out;
    }
}
