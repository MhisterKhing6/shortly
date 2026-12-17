package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.time.Year;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.BookingUpdate;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.CustomerInput;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.NewBooking;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.NewItem;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.PaymentInput;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.storage.StorageAuthorisation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCustomer;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.DueState;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.EventType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PaymentMethod;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ReceiptKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEvent;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageIncident;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePayment;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePhoto;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.model.storage.StorageReceipt;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/** Bookings, intake, payments and receipts (section 3.2). */
@Service
public class StorageBookingService {

    public static final int PAGE = 20;

    private final StorageCore core;
    private final StorageAccess access;

    public StorageBookingService(StorageCore core, StorageAccess access) {
        this.core = core;
        this.access = access;
    }

    public record Page<T>(List<T> items, long total) {}

    /** A booking with everything on it. */
    public static class BookingDetail {
        @JsonUnwrapped public StorageBooking booking;
        public List<StorageItem> items;
        public List<StorageEvent> events;
        public List<StorageAuthorisation> authorisations;
        public List<StoragePayment> payments;
        public List<StorageIncident> incidents;
        public List<StorageReceipt> receipts;
    }

    // ================= Read =================

    public Page<StorageBooking> list(String facilityId, String status, String due, String q, Integer page) {
        Caller c = access.require(Action.VIEW);
        Criteria cr = StorageAccess.scope(c, facilityId);
        if (status != null && !status.isBlank()) {
            if ("OPEN".equalsIgnoreCase(status)) cr = cr.and("status").in(BookingStatus.ACTIVE, BookingStatus.PART_RELEASED);
            else cr = cr.and("status").is(parseStatus(status));
        }
        if (q != null && !q.isBlank()) cr = cr.andOperator(matching(c, q.trim()));
        Query query = new Query(cr).with(Sort.by(Sort.Direction.DESC, "createdAt"));
        int p = page == null || page < 1 ? 1 : page;
        if (due == null || due.isBlank()) {
            long total = core.mongo().count(query, StorageBooking.class);
            List<StorageBooking> rows = core.mongo().find(query.skip((long) (p - 1) * PAGE).limit(PAGE), StorageBooking.class);
            return new Page<>(core.bookingViews(c, rows), total);
        }
        // Due state depends on each facility's timezone and rules, so it's worked out per booking.
        if (status == null || status.isBlank()) query.addCriteria(Criteria.where("status").in(BookingStatus.ACTIVE, BookingStatus.PART_RELEASED));
        List<StorageBooking> all = core.bookingViews(c, core.mongo().find(query, StorageBooking.class));
        Set<DueState> wanted = switch (due.toLowerCase(Locale.ROOT)) {
            case "soon" -> Set.of(DueState.SOON, DueState.DUE_TODAY);
            case "overdue" -> Set.of(DueState.OVERDUE);
            case "abandoned" -> Set.of(DueState.ABANDONED);
            default -> throw new FieldValidationException("due", "Use soon, overdue or abandoned.");
        };
        List<StorageBooking> hits = all.stream().filter(b -> b.getDueState() != null && wanted.contains(b.getDueState())).toList();
        int from = Math.min(hits.size(), (p - 1) * PAGE);
        return new Page<>(hits.subList(from, Math.min(hits.size(), from + PAGE)), hits.size());
    }

    private static BookingStatus parseStatus(String s) {
        try {
            return BookingStatus.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new FieldValidationException("status", "Unknown booking status.");
        }
    }

    /** Ref, name, phone or student ID. */
    private Criteria matching(Caller c, String q) {
        String rx = Pattern.quote(q);
        List<Criteria> or = new ArrayList<>();
        or.add(Criteria.where("ref").regex(rx, "i"));
        List<String> customers = customerIds(c.companyId(), q);
        if (!customers.isEmpty()) or.add(Criteria.where("customerId").in(customers));
        return new Criteria().orOperator(or.toArray(new Criteria[0]));
    }

    List<String> customerIds(String companyId, String q) {
        String rx = Pattern.quote(q);
        List<Criteria> or = new ArrayList<>(List.of(Criteria.where("name").regex(rx, "i"), Criteria.where("studentId").is(q)));
        if (StorageRules.validGhanaPhone(q)) or.add(Criteria.where("phone").is(PhoneNumberUtils.normalizeGhana(q)));
        return core.mongo().find(new Query(Criteria.where("companyId").is(companyId).orOperator(or.toArray(new Criteria[0]))).limit(500),
                StorageCustomer.class).stream().map(StorageCustomer::getId).toList();
    }

    public BookingDetail detail(String id) {
        Caller c = access.require(Action.VIEW);
        return detail(c, core.booking(c, id));
    }

    public BookingDetail detail(Caller c, StorageBooking b) {
        BookingDetail d = new BookingDetail();
        List<StorageItem> items = core.itemsOf(b.getId());
        List<StoragePayment> payments = core.paymentsOf(b.getId());
        StorageFacility f = core.facilityById(b.getFacilityId());
        d.booking = core.fill(c, b, items, payments, core.mongo().findById(b.getCustomerId(), StorageCustomer.class), f, System.currentTimeMillis());
        d.items = core.itemViews(items);
        d.payments = payments;
        d.events = core.mongo().find(new Query(Criteria.where("bookingId").is(b.getId())).with(Sort.by(Sort.Direction.DESC, "at")), StorageEvent.class);
        d.authorisations = core.mongo().find(new Query(Criteria.where("bookingId").is(b.getId())).with(Sort.by("createdAt")), StorageAuthorisation.class)
                .stream().map(a -> authorisationView(c, a)).toList();
        d.incidents = new StorageLabels(core).incidents(core.mongo().find(new Query(Criteria.where("bookingId").is(b.getId()))
                .with(Sort.by(Sort.Direction.DESC, "openedAt")), StorageIncident.class));
        d.receipts = core.mongo().find(new Query(Criteria.where("bookingId").is(b.getId())).with(Sort.by("at")), StorageReceipt.class);
        return d;
    }

    public static StorageAuthorisation authorisationView(Caller c, StorageAuthorisation a) {
        if (c.canSeeContacts()) return a;
        return StorageAuthorisation.builder().id(a.getId()).companyId(a.getCompanyId()).facilityId(a.getFacilityId()).bookingId(a.getBookingId())
                .name(a.getName()).phone(StorageRules.maskPhone(a.getPhone())).idType(a.getIdType()).idLast4(a.getIdLast4())
                .relationship(a.getRelationship()).itemIds(a.getItemIds()).validFrom(a.getValidFrom()).validUntil(a.getValidUntil())
                .source(a.getSource()).createdAt(a.getCreatedAt()).createdById(a.getCreatedById()).createdByName(a.getCreatedByName())
                .revokedAt(a.getRevokedAt()).revokedReason(a.getRevokedReason()).revokedByName(a.getRevokedByName()).build();
    }

    // ================= Intake =================

    private record PlannedItem(NewItem input, List<StoragePhoto> photos, StorageLocation location) {}

    /**
     * POST /bookings: the booking, customer, items, first custody events, payment and receipt in one transaction.
     * The same idempotencyKey returns the same booking and does nothing else.
     */
    public BookingDetail create(NewBooking body) {
        Caller c = access.require(Action.BOOK);
        if (body == null || StorageRules.blank(body.getIdempotencyKey())) {
            throw new FieldValidationException("idempotencyKey", "Missing idempotencyKey. Reload the page and try again.");
        }
        String key = body.getIdempotencyKey().trim();
        StorageBooking existing = byKey(c, key);
        if (existing != null) return detail(c, existing);

        if (StorageRules.blank(body.getFacilityId())) throw new FieldValidationException("facilityId", "Choose a facility.");
        StorageFacility f = core.facility(c, body.getFacilityId());
        if (!f.isActive()) throw new FieldValidationException("facilityId", "This facility is closed.");
        StoragePolicy policy = StorageCore.policy(f);
        long now = System.currentTimeMillis();
        Map<String, String> p = new LinkedHashMap<>();

        // Customer
        StorageCustomer known = null;
        if (!StorageRules.blank(body.getCustomerId())) known = core.find(c, body.getCustomerId(), StorageCustomer.class, "Customer");
        CustomerInput ci = body.getCustomer();
        if (known == null || ci != null) {
            CustomerInput check = mergedForCheck(known, ci);
            p.putAll(StorageRules.customerProblems("customer.", check.name(), check.phone(), check.email()));
        }
        String customerName = ci != null && !StorageRules.blank(ci.name()) ? ci.name().trim() : known != null ? known.getName() : null;

        // Items, photos, locations
        List<NewItem> items = body.getItems() == null ? List.of() : body.getItems();
        if (items.isEmpty()) p.put("items", "Add at least one item.");
        Set<String> allPhotoIds = new HashSet<>();
        items.forEach(i -> { if (i != null && i.getPhotoIds() != null) allPhotoIds.addAll(i.getPhotoIds()); });
        Map<String, StoragePhoto> photos = new HashMap<>();
        core.photos().usable(c.companyId(), new ArrayList<>(allPhotoIds)).forEach(ph -> photos.put(ph.getId(), ph));
        Map<String, Integer> plannedAt = new HashMap<>();
        Set<String> photoSeen = new HashSet<>();
        List<PlannedItem> planned = new ArrayList<>();
        for (int n = 0; n < items.size(); n++) {
            NewItem it = items.get(n);
            String prefix = "items." + n + ".";
            if (it == null) { p.put("items." + n, "Fill in the item."); continue; }
            List<StoragePhoto> mine = new ArrayList<>();
            for (String pid : it.getPhotoIds() == null ? List.<String>of() : it.getPhotoIds()) {
                StoragePhoto ph = photos.get(pid);
                if (ph == null) p.put(prefix + "photos", "A photo wasn't uploaded. Take it again.");
                else if (ph.getItemId() != null || !photoSeen.add(pid)) p.put(prefix + "photos", "A photo is already used on another item.");
                else mine.add(ph);
            }
            p.putAll(StorageRules.itemProblems(prefix, nz(it.getCategory()), nz(it.getSize()), nz(it.getDescription()),
                    mine.stream().map(ph -> ph.getKind().name()).toList(), it.getSealNumber(), policy));
            StorageLocation loc = null;
            if (!StorageRules.blank(it.getLocationId())) {
                loc = core.mongo().findOne(new Query(Criteria.where("_id").is(it.getLocationId()).and("companyId").is(c.companyId())), StorageLocation.class);
                int already = plannedAt.getOrDefault(it.getLocationId(), 0);
                String problem = loc == null ? "Choose a location in this facility."
                        : StorageRules.moveProblem(ItemStatus.RECEIVED, f.getId(), null, loc.getFacilityId(), loc.getId(), loc.getKind(),
                                loc.isActive(), loc.getCapacity(), core.heldAt(loc.getId()) + already);
                if (problem != null) p.put(prefix + "locationId", problem);
                else plannedAt.merge(loc.getId(), 1, Integer::sum);
            }
            planned.add(new PlannedItem(it, mine, loc));
        }
        p.putAll(StorageRules.duplicateSeals(items.stream().map(i -> i == null ? null : i.getSealNumber()).toList(), heldSeals(f.getId())));

        // Consent, dates, payment
        StorageBooking.Consent consent = body.getConsent() == null ? new StorageBooking.Consent() : body.getConsent();
        p.putAll(StorageRules.consentProblems(consent.getTermsVersion(), consent.getAcceptedAt(), consent.getMethod(),
                consent.isProhibitedDeclared(), consent.getTypedName(), customerName, policy.getTermsVersion()));
        Long dueAt = body.getDueAt() != null ? body.getDueAt() : now + policy.getDefaultStorageDays() * StorageRules.DAY_MS;
        if (dueAt <= now) p.put("dueAt", "Choose a collection date in the future.");
        PaymentInput pay = body.getPayment();
        if (pay != null && pay.amount() != null && pay.amount() > 0) p.putAll(paymentProblems("payment.", pay));
        if (!p.isEmpty()) throw new FieldValidationException(p);
        if (pay != null && pay.amount() != null && pay.amount() > 0) requireWaiverRights(c, pay, null);

        double baseFee = StorageRules.baseFeeOf(policy, planned.stream().map(x -> x.input().getSize()).toList());
        StorageCustomer knownCustomer = known;
        StorageBooking created;
        try {
            created = core.inTransaction(() -> {
                StorageCustomer customer = upsertCustomer(c, knownCustomer, ci, now);
                long seq = core.nextSeq("booking", c.companyId());
                StorageBooking b = core.mongo().insert(StorageBooking.builder()
                        .companyId(c.companyId()).facilityId(f.getId())
                        .ref(StorageRules.bookingRef(Year.now(StorageCore.zone(f)).getValue(), seq)).seq(seq)
                        .customerId(customer.getId()).status(BookingStatus.ACTIVE)
                        .itemCount(planned.size()).heldCount(planned.size())
                        .startAt(now).dueAt(dueAt).createdAt(now).createdById(c.id()).createdByName(c.name())
                        .consent(consent).baseFee(baseFee).notes(body.getNotes())
                        .receiptToken(StorageCore.token("rc_", 22)).idempotencyKey(key).updatedAt(now)
                        .build());
                List<StorageReceipt.Line> lines = new ArrayList<>();
                int n = 0;
                for (PlannedItem pi : planned) {
                    n++;
                    NewItem it = pi.input();
                    StorageItem item = core.mongo().insert(StorageItem.builder()
                            .companyId(c.companyId()).facilityId(f.getId()).bookingId(b.getId()).bookingRef(b.getRef())
                            .customerName(customer.getName())
                            .ref(StorageRules.itemRef(f.getCode(), f.getNumber(), seq, n)).number(n)
                            .category(it.getCategory().trim()).description(it.getDescription().trim()).size(it.getSize().trim().toUpperCase(Locale.ROOT))
                            .colour(it.getColour()).brand(it.getBrand()).sealNumber(blankToNull(it.getSealNumber()))
                            .condition(it.getCondition())
                            .photos(new ArrayList<>(pi.photos().stream().map(StoragePhotoService::ref).toList()))
                            .status(pi.location() == null ? ItemStatus.RECEIVED : ItemStatus.IN_STORAGE)
                            .locationId(pi.location() == null ? null : pi.location().getId())
                            .qrToken(StorageCore.token("sq_", 18))
                            .receivedAt(now).receivedById(c.id()).receivedByName(c.name())
                            .createdAt(now).updatedAt(now)
                            .build());
                    for (StoragePhoto ph : pi.photos()) claimPhoto(ph.getId(), item.getId());
                    core.event(c, item, EventType.BOOKED, "Booking " + b.getRef());
                    core.event(c, item, EventType.RECEIVED, null, null, null, ItemStatus.RECEIVED, null, null);
                    for (StoragePhoto ph : pi.photos()) core.event(c, item, EventType.PHOTO_ADDED, ph.getKind().name() + " photo " + ph.getId());
                    if (pi.location() != null) {
                        core.event(c, item, EventType.PLACED, null, pi.location().getId(), ItemStatus.RECEIVED, ItemStatus.IN_STORAGE, null, null);
                    }
                    lines.add(StorageReceipt.Line.builder().itemId(item.getId()).ref(item.getRef()).category(item.getCategory()).description(item.getDescription()).build());
                }
                double paid = 0;
                if (pay != null && pay.amount() != null && pay.amount() > 0) {
                    StoragePayment sp = insertPayment(c, b, pay);
                    paid = sp.getMethod() == PaymentMethod.REFUND ? -sp.getAmount() : sp.getAmount();
                }
                core.mongo().insert(StorageReceipt.builder().companyId(c.companyId()).facilityId(f.getId()).bookingId(b.getId())
                        .bookingRef(b.getRef()).kind(ReceiptKind.INTAKE).at(now).items(lines).customerName(customer.getName())
                        .feesDue(baseFee).paid(StorageRules.round2(paid)).byName(c.name())
                        .sentTo(policy.isNotifyOnIntake() ? StorageRules.maskPhone(customer.getPhone()) : null).build());
                return b;
            });
        } catch (DuplicateKeyException dup) {
            // Another request with the same key won the race.
            StorageBooking again = byKey(c, key);
            if (again != null) return detail(c, again);
            throw dup;
        }

        StorageCustomer customer = core.mongo().findById(created.getCustomerId(), StorageCustomer.class);
        core.audit(c, "BOOKING_CREATED", created.getRef(), planned.size() + " items, due " + new java.util.Date(dueAt), f.getId());
        if (pay != null && pay.amount() != null && pay.amount() > 0) {
            core.audit(c, "PAYMENT", created.getRef(), pay.method() + " " + pay.amount(), f.getId());
        }
        if (policy.isNotifyOnIntake() && customer != null) {
            core.sms(customer.getPhone(), orgName(f) + ": " + planned.size() + (planned.size() == 1 ? " item" : " items")
                    + " stored, ref " + created.getRef() + ". Collect by " + StorageSms.date(dueAt, f) + ". Your receipt: "
                    + core.webLink("/s/" + created.getReceiptToken()));
        }
        return detail(c, created);
    }

    private String orgName(StorageFacility f) {
        return f.getName();
    }

    private StorageBooking byKey(Caller c, String key) {
        StorageBooking b = core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId()).and("idempotencyKey").is(key)), StorageBooking.class);
        if (b != null) StorageAccess.requireFacility(c, b.getFacilityId());
        return b;
    }

    private static CustomerInput mergedForCheck(StorageCustomer known, CustomerInput ci) {
        if (known == null) return ci == null ? new CustomerInput(null, null, null, null, null, null) : ci;
        return new CustomerInput(
                ci == null || StorageRules.blank(ci.name()) ? known.getName() : ci.name(),
                ci == null || StorageRules.blank(ci.phone()) ? known.getPhone() : ci.phone(),
                ci == null || StorageRules.blank(ci.email()) ? known.getEmail() : ci.email(),
                null, null, null);
    }

    /** A returning student (same phone) reuses the record; details change only when given. */
    private StorageCustomer upsertCustomer(Caller c, StorageCustomer known, CustomerInput ci, long now) {
        StorageCustomer cu = known;
        if (cu == null && ci != null) {
            cu = core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId())
                    .and("phone").is(PhoneNumberUtils.normalizeGhana(ci.phone()))), StorageCustomer.class);
        }
        if (cu == null) {
            return core.mongo().insert(StorageCustomer.builder().companyId(c.companyId()).name(ci.name().trim())
                    .phone(PhoneNumberUtils.normalizeGhana(ci.phone())).email(blankToNull(ci.email())).studentId(blankToNull(ci.studentId()))
                    .institution(blankToNull(ci.institution())).hall(blankToNull(ci.hall())).createdAt(now).updatedAt(now).build());
        }
        if (ci != null) {
            applyCustomer(cu, ci);
            cu.setUpdatedAt(now);
            cu = core.mongo().save(cu);
        }
        return cu;
    }

    private static void applyCustomer(StorageCustomer cu, CustomerInput ci) {
        if (!StorageRules.blank(ci.name())) cu.setName(ci.name().trim());
        if (!StorageRules.blank(ci.phone())) cu.setPhone(PhoneNumberUtils.normalizeGhana(ci.phone()));
        if (!StorageRules.blank(ci.email())) cu.setEmail(ci.email().trim());
        if (!StorageRules.blank(ci.studentId())) cu.setStudentId(ci.studentId().trim());
        if (!StorageRules.blank(ci.institution())) cu.setInstitution(ci.institution().trim());
        if (!StorageRules.blank(ci.hall())) cu.setHall(ci.hall().trim());
    }

    /** Links a photo to an item; a photo already used elsewhere is a 409 (and rolls the intake back). */
    void claimPhoto(String photoId, String itemId) {
        var r = core.mongo().updateFirst(new Query(Criteria.where("_id").is(photoId).and("itemId").is(null)),
                new Update().set("itemId", itemId), StoragePhoto.class);
        if (r.getModifiedCount() == 0) throw StorageCore.conflict("A photo is already used on another item. Take it again.");
    }

    Set<String> heldSeals(String facilityId) {
        Set<String> out = new HashSet<>();
        core.mongo().find(new Query(Criteria.where("facilityId").is(facilityId).and("status").in(StorageRules.HELD).and("sealNumber").ne(null)),
                StorageItem.class).forEach(i -> out.add(i.getSealNumber().trim().toUpperCase(Locale.ROOT)));
        return out;
    }

    // ================= Change =================

    public BookingDetail update(String id, BookingUpdate body) {
        Caller c = access.require(Action.BOOK);
        StorageBooking b = core.booking(c, id);
        if (body == null) return detail(c, b);
        if (b.getStatus() == BookingStatus.CANCELLED || b.getStatus() == BookingStatus.CLOSED) {
            throw StorageCore.conflict(b.getRef() + ": This booking is " + b.getStatus().name().toLowerCase() + ".");
        }
        long now = System.currentTimeMillis();
        Map<String, String> p = new LinkedHashMap<>();
        if (body.dueAt() != null && body.dueAt() <= now) p.put("dueAt", "Choose a collection date in the future.");
        StorageCustomer cu = core.mongo().findById(b.getCustomerId(), StorageCustomer.class);
        if (body.customer() != null && cu != null) {
            CustomerInput check = mergedForCheck(cu, body.customer());
            p.putAll(StorageRules.customerProblems("customer.", check.name(), check.phone(), check.email()));
        }
        if (!p.isEmpty()) throw new FieldValidationException(p);
        List<String> changes = new ArrayList<>();
        Update u = new Update().set("updatedAt", now);
        if (body.dueAt() != null && !body.dueAt().equals(b.getDueAt())) {
            u.set("dueAt", body.dueAt());
            changes.add("due date " + b.getDueAt() + " -> " + body.dueAt());
        }
        if (body.notes() != null && !body.notes().equals(b.getNotes())) {
            u.set("notes", body.notes());
            changes.add("notes changed");
        }
        core.mongo().updateFirst(new Query(Criteria.where("_id").is(b.getId())), u, StorageBooking.class);
        if (body.customer() != null && cu != null) {
            String before = customerLine(cu);
            applyCustomer(cu, body.customer());
            String after = customerLine(cu);
            if (!before.equals(after)) {
                cu.setUpdatedAt(now);
                core.mongo().save(cu);
                // Masked in the event note, so the custody history doesn't spread contact details.
                String note = "Customer details: " + maskedLine(before) + " -> " + maskedLine(after);
                for (StorageItem i : core.itemsOf(b.getId())) core.event(c, i, EventType.DETAILS_EDITED, note);
                core.mongo().updateMulti(new Query(Criteria.where("bookingId").is(b.getId())), new Update().set("customerName", cu.getName()), StorageItem.class);
                changes.add("customer details changed");
            }
        }
        if (!changes.isEmpty()) core.audit(c, "BOOKING_EDITED", b.getRef(), String.join("; ", changes), b.getFacilityId());
        return detail(c, core.mongo().findById(b.getId(), StorageBooking.class));
    }

    private static String customerLine(StorageCustomer cu) {
        return cu.getName() + "|" + cu.getPhone() + "|" + cu.getEmail() + "|" + cu.getStudentId() + "|" + cu.getInstitution() + "|" + cu.getHall();
    }

    private static String maskedLine(String line) {
        String[] f = line.split("\\|", -1);
        return "name=" + f[0] + ", phone=" + StorageRules.maskPhone(nullIfText(f[1])) + ", email=" + StorageRules.maskEmail(nullIfText(f[2]))
                + ", studentId=" + StorageRules.maskStudentId(nullIfText(f[3])) + ", institution=" + f[4] + ", hall=" + f[5];
    }

    private static String nullIfText(String s) {
        return "null".equals(s) ? null : s;
    }

    public BookingDetail cancel(String id, String reason) {
        Caller c = access.require(Action.BOOK);
        StorageBooking b = core.booking(c, id);
        if (reason == null || reason.trim().length() < 5) throw new FieldValidationException("reason", "Give a reason (at least 5 characters).");
        if (b.getCancelledAt() != null) throw StorageCore.conflict(b.getRef() + ": Already cancelled.");
        boolean stored = core.itemsOf(b.getId()).stream().anyMatch(i -> i.getStatus() != ItemStatus.EXPECTED && i.getStatus() != ItemStatus.DECLINED);
        if (stored) throw StorageCore.conflict("Items from this booking are in storage. Release or decline them instead of cancelling.");
        core.mongo().updateFirst(new Query(Criteria.where("_id").is(b.getId())),
                new Update().set("cancelledAt", System.currentTimeMillis()).set("cancelReason", reason.trim()), StorageBooking.class);
        b = core.refreshBooking(core.mongo().findById(b.getId(), StorageBooking.class));
        core.audit(c, "BOOKING_CANCELLED", b.getRef(), reason.trim(), b.getFacilityId());
        return detail(c, b);
    }

    public Map<String, String> sendReceipt(String id) {
        Caller c = access.require(Action.PAY);
        StorageBooking b = core.booking(c, id);
        StorageCustomer cu = core.mongo().findById(b.getCustomerId(), StorageCustomer.class);
        if (cu == null || StorageRules.blank(cu.getPhone())) throw StorageCore.conflict("There's no phone number on this booking.");
        StorageFacility f = core.facilityById(b.getFacilityId());
        core.sms(cu.getPhone(), f.getName() + ": your storage receipt for " + b.getRef() + ": " + core.webLink("/s/" + b.getReceiptToken()));
        core.audit(c, "RECEIPT_SENT", b.getRef(), "to " + StorageRules.maskPhone(cu.getPhone()), b.getFacilityId());
        return Map.of("sentTo", StorageRules.maskPhone(cu.getPhone()));
    }

    // ================= Payments =================

    public StoragePayment pay(String bookingId, PaymentInput body) {
        Caller c = access.require(Action.PAY);
        StorageBooking b = core.booking(c, bookingId);
        if (b.getCancelledAt() != null) throw StorageCore.conflict(b.getRef() + ": This booking is cancelled.");
        if (body == null) throw new FieldValidationException("amount", "Enter an amount above 0.");
        Map<String, String> p = paymentProblems("", body);
        if (!p.isEmpty()) throw new FieldValidationException(p);
        StorageOverride override = requireWaiverRights(c, body, b);
        StoragePayment sp = core.inTransaction(() -> {
            if (override != null) useOverride(override, "payment " + body.method());
            return insertPayment(c, b, body);
        });
        core.audit(c, "PAYMENT", b.getRef(), body.method() + " " + StorageRules.round2(body.amount())
                + (override != null ? " (approval " + override.getId() + ")" : ""), b.getFacilityId());
        return sp;
    }

    private static Map<String, String> paymentProblems(String prefix, PaymentInput pay) {
        Map<String, String> p = new LinkedHashMap<>();
        if (pay.amount() == null || pay.amount() <= 0) p.put(prefix + "amount", "Enter an amount above 0.");
        if (pay.method() == null) p.put(prefix + "method", "Choose how they paid.");
        else if ((pay.method() == PaymentMethod.MOMO || pay.method() == PaymentMethod.CARD) && StorageRules.blank(pay.reference())) {
            p.put(prefix + "reference", "Enter the transaction reference.");
        } else if ((pay.method() == PaymentMethod.WAIVER || pay.method() == PaymentMethod.REFUND)
                && (pay.note() == null || pay.note().trim().length() < 10)) {
            p.put(prefix + "note", "Say why (at least 10 characters).");
        }
        return p;
    }

    /** Waivers and refunds: a supervisor, or someone with an approved WAIVE_FEES override for this booking. */
    private StorageOverride requireWaiverRights(Caller c, PaymentInput pay, StorageBooking b) {
        if (pay.method() != PaymentMethod.WAIVER && pay.method() != PaymentMethod.REFUND) return null;
        if (c.can(Action.WAIVE_FEES)) return null;
        if (b == null || StorageRules.blank(pay.overrideId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a supervisor can waive or refund fees.");
        }
        StorageOverride o = core.mongo().findOne(new Query(Criteria.where("_id").is(pay.overrideId()).and("companyId").is(c.companyId())), StorageOverride.class);
        if (o == null || o.getStatus() != OverrideStatus.APPROVED || o.getKind() != OverrideKind.WAIVE_FEES || !Objects.equals(o.getBookingId(), b.getId())) {
            throw StorageCore.conflict("That approval isn't valid any more.");
        }
        return o;
    }

    StoragePayment insertPayment(Caller c, StorageBooking b, PaymentInput pay) {
        return core.mongo().insert(StoragePayment.builder()
                .companyId(c.companyId()).facilityId(b.getFacilityId()).bookingId(b.getId())
                .amount(StorageRules.round2(pay.amount())).method(pay.method()).reference(blankToNull(pay.reference()))
                .note(blankToNull(pay.note())).overrideId(blankToNull(pay.overrideId()))
                .at(System.currentTimeMillis()).byId(c.id()).byName(c.name())
                .build());
    }

    /** Marks an approved override used; a second use (race) is a 409. */
    void useOverride(StorageOverride o, String usedFor) {
        var r = core.mongo().updateFirst(new Query(Criteria.where("_id").is(o.getId()).and("status").is(OverrideStatus.APPROVED)),
                new Update().set("status", OverrideStatus.USED).set("usedAt", System.currentTimeMillis()).set("usedFor", usedFor), StorageOverride.class);
        if (r.getModifiedCount() == 0) throw StorageCore.conflict("That approval isn't valid any more.");
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
