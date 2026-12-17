package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.AuthorisationBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.ReleaseInput;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.storage.StorageAuthorisation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCustomer;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.CollectorType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.EventType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PhotoKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ReceiptKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOtp;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.model.storage.StorageReceipt;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageBookingService.BookingDetail;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/** Collection (section 3.4): authorisations, the one-time code and release; plus the student's public receipt (3.12). */
@Service
public class StorageReleaseService {

    public static final long OTP_TTL_MS = 10 * 60_000L;
    public static final long OTP_RESEND_MS = 60_000L;
    public static final int OTP_MAX_WRONG = 5;
    public static final long RECEIPT_DAYS_AFTER_CLOSE = 90;

    private final StorageCore core;
    private final StorageAccess access;
    private final StorageBookingService bookings;
    private final PasswordEncoder passwordEncoder;

    public StorageReleaseService(StorageCore core, StorageAccess access, StorageBookingService bookings, PasswordEncoder passwordEncoder) {
        this.core = core;
        this.access = access;
        this.bookings = bookings;
        this.passwordEncoder = passwordEncoder;
    }

    // ================= Authorisations =================

    public StorageAuthorisation authorise(String bookingId, AuthorisationBody body) {
        Caller c = access.require(Action.AUTHORISE);
        StorageBooking b = openBooking(c, bookingId);
        if (body == null) throw new FieldValidationException("name", "Enter the representative's name.");
        long now = System.currentTimeMillis();
        Long from = body.validFrom() == null ? now : body.validFrom();
        Map<String, String> p = StorageRules.authorisationProblems(body.name(), body.phone(), body.idLast4(), from, body.validUntil(), now);
        if (body.source() == null) p.put("source", "Say how the student authorised this person.");
        List<String> itemIds = body.itemIds() == null ? new ArrayList<>() : new ArrayList<>(new HashSet<>(body.itemIds()));
        Set<String> own = new HashSet<>(core.itemsOf(b.getId()).stream().map(StorageItem::getId).toList());
        if (!own.containsAll(itemIds)) p.put("itemIds", "Choose items from this booking.");
        if (!p.isEmpty()) throw new FieldValidationException(p);
        StorageAuthorisation a = core.mongo().insert(StorageAuthorisation.builder()
                .companyId(c.companyId()).facilityId(b.getFacilityId()).bookingId(b.getId())
                .name(body.name().trim()).phone(PhoneNumberUtils.normalizeGhana(body.phone()))
                .idType(StorageBookingService.blankToNull(body.idType())).idLast4(body.idLast4().trim().toUpperCase())
                .relationship(StorageBookingService.blankToNull(body.relationship())).itemIds(itemIds)
                .validFrom(from).validUntil(body.validUntil()).source(body.source())
                .createdAt(now).createdById(c.id()).createdByName(c.name())
                .build());
        core.audit(c, "AUTHORISATION_ADDED", b.getRef(), a.getName() + " until " + new java.util.Date(a.getValidUntil())
                + " (" + a.getSource() + ", " + (itemIds.isEmpty() ? "all items" : itemIds.size() + " items") + ")", b.getFacilityId());
        return StorageBookingService.authorisationView(c, a);
    }

    public StorageAuthorisation revoke(String id, String reason) {
        Caller c = access.require(Action.AUTHORISE);
        StorageAuthorisation a = core.find(c, id, StorageAuthorisation.class, "Authorisation");
        StorageAccess.requireFacility(c, a.getFacilityId());
        if (reason == null || reason.trim().length() < 5) throw new FieldValidationException("reason", "Give a reason (at least 5 characters).");
        if (a.getRevokedAt() != null) throw StorageCore.conflict("This authorisation was already revoked.");
        a.setRevokedAt(System.currentTimeMillis());
        a.setRevokedReason(reason.trim());
        a.setRevokedByName(c.name());
        core.mongo().save(a);
        StorageBooking b = core.mongo().findById(a.getBookingId(), StorageBooking.class);
        core.audit(c, "AUTHORISATION_REVOKED", b == null ? a.getBookingId() : b.getRef(), a.getName() + ": " + reason.trim(), a.getFacilityId());
        return StorageBookingService.authorisationView(c, a);
    }

    // ================= One-time code =================

    public record OtpSent(String sentTo, long expiresAt) {}

    /** Sends a 6-digit code by SMS, only to the phone on the customer record. A new send replaces the old code. */
    public OtpSent sendCode(String bookingId) {
        Caller c = access.require(Action.RELEASE);
        StorageBooking b = openBooking(c, bookingId);
        StorageCustomer cu = core.mongo().findById(b.getCustomerId(), StorageCustomer.class);
        if (cu == null || StorageRules.blank(cu.getPhone())) throw StorageCore.conflict("There's no phone number on this booking.");
        long now = System.currentTimeMillis();
        StorageOtp old = core.mongo().findById(b.getId(), StorageOtp.class);
        if (old != null && now - old.getSentAt() < OTP_RESEND_MS) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "A code was just sent. Wait a minute before sending another.");
        }
        String code = StorageCore.sixDigits();
        String sentTo = StorageRules.maskPhone(cu.getPhone());
        StorageOtp otp = StorageOtp.builder().id(b.getId()).companyId(c.companyId()).codeHash(passwordEncoder.encode(code))
                .sentTo(sentTo).sentAt(now).expiresAt(now + OTP_TTL_MS).wrongTries(0).build();
        core.mongo().save(otp);
        core.sms(cu.getPhone(), "Your collection code is " + code + ". Only give it to the person collecting for you. It expires in 10 minutes.");
        core.audit(c, "CODE_SENT", b.getRef(), "to " + sentTo, b.getFacilityId());
        return new OtpSent(sentTo, otp.getExpiresAt());
    }

    /** null when the code is right; otherwise throws (400 wrong/expired, 429 too many tries). */
    private void checkCode(StorageBooking b, String code) {
        StorageOtp otp = core.mongo().findById(b.getId(), StorageOtp.class);
        long now = System.currentTimeMillis();
        if (otp == null) throw new FieldValidationException("otp", "Send a code to the student's phone first.");
        if (otp.getWrongTries() >= OTP_MAX_WRONG) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong codes. Send a new code.");
        if (now > otp.getExpiresAt()) throw new FieldValidationException("otp", "The code has expired. Send a new code.");
        if (code != null && passwordEncoder.matches(code.trim(), otp.getCodeHash())) return;
        StorageOtp after = core.mongo().findAndModify(new Query(Criteria.where("_id").is(b.getId())),
                new Update().inc("wrongTries", 1), FindAndModifyOptions.options().returnNew(true), StorageOtp.class);
        int left = OTP_MAX_WRONG - (after == null ? OTP_MAX_WRONG : after.getWrongTries());
        if (left <= 0) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong codes. Send a new code.");
        throw new FieldValidationException("otp", "Wrong code. " + left + (left == 1 ? " try left." : " tries left."));
    }

    // ================= Release =================

    public record ReleaseResult(StorageReceipt receipt, BookingDetail booking) {}

    /** POST /bookings/{id}/release: checks in the spec's order, then all effects in one transaction. */
    public ReleaseResult release(String bookingId, ReleaseInput in) {
        Caller c = access.require(Action.RELEASE);
        StorageBooking b = openBooking(c, bookingId);
        if (in == null) throw new FieldValidationException("itemIds", "Choose the items being collected.");
        StorageFacility f = core.facilityById(b.getFacilityId());
        StoragePolicy policy = StorageCore.policy(f);
        long now = System.currentTimeMillis();

        // 1. Items
        List<StorageItem> all = core.itemsOf(b.getId());
        Map<String, StorageItem> byId = new LinkedHashMap<>();
        all.forEach(i -> byId.put(i.getId(), i));
        List<String> itemIds = in.itemIds() == null ? List.of() : new ArrayList<>(new java.util.LinkedHashSet<>(in.itemIds()));
        if (itemIds.isEmpty()) throw new FieldValidationException("itemIds", "Choose the items being collected.");
        for (String id : itemIds) if (!byId.containsKey(id)) throw new FieldValidationException("itemIds", "An item isn't in this booking.");
        List<StorageItem> items = itemIds.stream().map(byId::get).toList();

        // 2. Override
        StorageOverride override = null;
        if (!StorageRules.blank(in.overrideId())) {
            override = core.mongo().findOne(new Query(Criteria.where("_id").is(in.overrideId()).and("companyId").is(c.companyId())), StorageOverride.class);
            boolean covers = override != null && (override.getItemIds() == null || override.getItemIds().isEmpty()
                    ? Objects.equals(override.getBookingId(), b.getId()) : override.getItemIds().containsAll(itemIds));
            if (override == null || override.getStatus() != OverrideStatus.APPROVED || override.getKind() != OverrideKind.RELEASE || !covers) {
                throw StorageCore.conflict("That approval isn't valid any more.");
            }
        }
        boolean approved = override != null;

        // 3. Blocks
        List<String> blocks = new ArrayList<>();
        for (StorageItem i : items) {
            String why = StorageRules.itemReleaseBlock(i.getStatus(), approved, Objects.equals(i.getReceivedById(), c.id()),
                    policy.isSeparateIntakeAndRelease(), c.supervisor());
            if (why != null) blocks.add(i.getRef() + ": " + why);
        }
        if (!blocks.isEmpty()) throw StorageCore.conflict(String.join(" ", blocks));

        // 4. Code
        boolean codeVerified = false;
        if (policy.isOtpRequired()) {
            if (StorageRules.blank(in.otp()) && approved) {
                codeVerified = false; // a supervisor approval stands in for the code (recorded on the event)
            } else {
                checkCode(b, in.otp());
                codeVerified = true;
            }
        }

        // 5. The rest
        StorageCustomer cu = core.mongo().findById(b.getCustomerId(), StorageCustomer.class);
        boolean representative = in.collectorType() == CollectorType.REPRESENTATIVE;
        StorageAuthorisation auth = null;
        String repProblem = null;
        if (representative) {
            auth = StorageRules.blank(in.authorisationId()) ? null
                    : core.mongo().findOne(new Query(Criteria.where("_id").is(in.authorisationId()).and("bookingId").is(b.getId())), StorageAuthorisation.class);
            repProblem = representativeProblem(auth, itemIds, in.idLast4(), now);
        }
        String collectorName = representative ? (auth == null ? StorageRules.blank(in.collectorName()) ? "" : in.collectorName() : auth.getName())
                : cu == null ? "" : cu.getName();
        StorageCore.Money money = StorageCore.money(b, all, core.paymentsOf(b.getId()), f, now);
        Map<String, Boolean> hasSeal = new HashMap<>();
        items.forEach(i -> hasSeal.put(i.getId(), !StorageRules.blank(i.getSealNumber())));
        Map<String, String> p = StorageRules.releaseProblems(policy, representative, repProblem, in.idChecked(), money.settled(), approved,
                itemIds, hasSeal, in.checks(), in.acknowledgement() == null ? null : in.acknowledgement().typedName(),
                in.acknowledgement() == null ? null : in.acknowledgement().acceptedAt(), collectorName);
        if (!p.isEmpty()) throw new FieldValidationException(p);

        // 6. Effect
        StorageOverride usedOverride = override;
        String note = (representative ? "Collected by representative " + collectorName : "Collected by the owner")
                + (codeVerified ? "; code verified" : policy.isOtpRequired() ? "; no code (supervisor approval)" : "")
                + (in.idChecked() ? "; ID checked" + (StorageRules.blank(in.idType()) ? "" : " (" + in.idType().trim() + ")") : "")
                + (usedOverride != null ? "; approval " + usedOverride.getId() : "")
                + (money.settled() ? "" : "; balance GHS " + String.format("%.2f", money.balance()));
        String finalCollector = collectorName;
        StorageReceipt receipt = core.inTransaction(() -> {
            List<StorageReceipt.Line> lines = new ArrayList<>();
            for (StorageItem i : items) {
                // Race safety: only an item still in the status we checked can be released.
                StorageItem done = core.mongo().findAndModify(
                        new Query(Criteria.where("_id").is(i.getId()).and("status").is(i.getStatus())),
                        new Update().set("status", ItemStatus.RELEASED).set("releasedAt", now).set("releasedToName", finalCollector)
                                .unset("locationId").set("updatedAt", now),
                        FindAndModifyOptions.options().returnNew(true), StorageItem.class);
                if (done == null) throw StorageCore.conflict(i.getRef() + ": Already released.");
                core.event(c, i, EventType.RELEASED, i.getLocationId(), null, i.getStatus(), ItemStatus.RELEASED, note, null);
                lines.add(StorageReceipt.Line.builder().itemId(i.getId()).ref(i.getRef()).category(i.getCategory()).description(i.getDescription()).build());
            }
            if (usedOverride != null) bookings.useOverride(usedOverride, "release of " + items.size() + " items");
            core.mongo().remove(new Query(Criteria.where("_id").is(b.getId())), StorageOtp.class);
            return core.mongo().insert(StorageReceipt.builder().companyId(c.companyId()).facilityId(b.getFacilityId()).bookingId(b.getId())
                    .bookingRef(b.getRef()).kind(ReceiptKind.RELEASE).at(now).items(lines).customerName(cu == null ? null : cu.getName())
                    .collectorType(representative ? CollectorType.REPRESENTATIVE : CollectorType.OWNER).collectorName(finalCollector)
                    .feesDue(money.feesDue()).paid(money.paid()).byName(c.name())
                    .sentTo(cu == null ? null : StorageRules.maskPhone(cu.getPhone())).build());
        });
        StorageBooking after = core.refreshBooking(b);
        core.audit(c, "RELEASE", b.getRef(), items.size() + " items to " + finalCollector + "; " + note, b.getFacilityId());
        if (cu != null) {
            core.sms(cu.getPhone(), items.size() + (items.size() == 1 ? " item" : " items") + " from " + b.getRef() + " were collected by "
                    + finalCollector + " at " + StorageSms.time(now, f) + "." + (StorageRules.blank(f.getPhone()) ? "" : " Not you? Call " + f.getPhone() + "."));
        }
        return new ReleaseResult(receipt, bookings.detail(c, after));
    }

    /** Why a representative can't collect these items (BR-06), or null. */
    static String representativeProblem(StorageAuthorisation a, List<String> itemIds, String idLast4, long now) {
        if (a == null) return "Choose the student's authorisation for this person.";
        if (a.getRevokedAt() != null) return "This authorisation was revoked.";
        if (a.getValidFrom() != null && now < a.getValidFrom()) return "This authorisation hasn't started yet.";
        if (a.getValidUntil() == null || now > a.getValidUntil()) return "This authorisation has expired.";
        if (a.getItemIds() != null && !a.getItemIds().isEmpty() && !a.getItemIds().containsAll(itemIds)) return "This authorisation doesn't cover all these items.";
        if (idLast4 == null || !idLast4.trim().equalsIgnoreCase(a.getIdLast4())) return "The ID digits don't match the authorisation.";
        return null;
    }

    private StorageBooking openBooking(Caller c, String id) {
        StorageBooking b = core.booking(c, id);
        if (b.getStatus() == BookingStatus.CANCELLED) throw StorageCore.conflict(b.getRef() + ": This booking is cancelled.");
        if (b.getStatus() == BookingStatus.CLOSED) throw StorageCore.conflict(b.getRef() + ": Every item has been collected.");
        return b;
    }

    // ================= Public receipt (no token) =================

    public record PublicItem(String ref, String category, String description, ItemStatus status, String photoUrl) {}

    public record PublicAuthorisation(String name, Long validUntil, boolean revoked) {}

    public record PublicFacility(String name, String address, String phone, String openingHours) {}

    public record PublicReceipt(PublicFacility facility, String firstName, String bookingRef, BookingStatus status,
                                Long startAt, Long dueAt, List<PublicItem> items, double feesDue, double paid,
                                String termsVersion, Long termsAcceptedAt, List<PublicAuthorisation> authorisations,
                                String collectionNote) {}

    private static final long RATE_WINDOW_MS = 60_000;
    private static final int RATE_LIMIT = 30;
    private final Map<String, long[]> hits = new ConcurrentHashMap<>();

    /** What the student sees from the SMS link. Only what's listed in 3.12: no staff names, shelves, phones or IDs. */
    public PublicReceipt publicReceipt(String token, String ip) {
        rateLimit(ip);
        if (token == null || !token.startsWith("rc_") || token.length() < 14) throw StorageCore.notFound("Receipt");
        StorageBooking b = core.mongo().findOne(new Query(Criteria.where("receiptToken").is(token)), StorageBooking.class);
        long now = System.currentTimeMillis();
        if (b == null || (b.getClosedAt() != null && now > b.getClosedAt() + RECEIPT_DAYS_AFTER_CLOSE * StorageRules.DAY_MS)) {
            throw StorageCore.notFound("Receipt");
        }
        StorageFacility f = core.facilityById(b.getFacilityId());
        StorageCustomer cu = core.mongo().findById(b.getCustomerId(), StorageCustomer.class);
        List<StorageItem> items = core.itemsOf(b.getId());
        StorageCore.Money money = StorageCore.money(b, items, core.paymentsOf(b.getId()), f, now);
        List<PublicItem> pItems = items.stream().map(i -> new PublicItem(i.getRef(), i.getCategory(), i.getDescription(), i.getStatus(),
                i.getPhotos().stream().filter(ph -> ph.getKind() == PhotoKind.OVERALL).findFirst()
                        .map(ph -> core.photos().usable(b.getCompanyId(), List.of(ph.getId())).stream().findFirst()
                                .map(sp -> core.photos().url(sp.getObjectKey())).orElse(null)).orElse(null))).toList();
        List<PublicAuthorisation> auths = core.mongo().find(new Query(Criteria.where("bookingId").is(b.getId())).with(Sort.by("createdAt")),
                StorageAuthorisation.class).stream().map(a -> new PublicAuthorisation(a.getName(), a.getValidUntil(), a.getRevokedAt() != null)).toList();
        StoragePolicy policy = StorageCore.policy(f);
        return new PublicReceipt(
                f == null ? null : new PublicFacility(f.getName(), f.getAddress(), f.getPhone(), f.getOpeningHours()),
                cu == null ? null : StorageRules.firstName(cu.getName()), b.getRef(), b.getStatus(), b.getStartAt(), b.getDueAt(),
                pItems, money.feesDue(), money.paid(),
                b.getConsent() == null ? null : b.getConsent().getTermsVersion(), b.getConsent() == null ? null : b.getConsent().getAcceptedAt(),
                auths, policy.getCollectionNote());
    }

    /** Simple per-IP limit for the public receipt: 30 requests a minute. */
    private void rateLimit(String ip) {
        String key = ip == null ? "unknown" : ip;
        long now = System.currentTimeMillis();
        long[] w = hits.compute(key, (k, v) -> v == null || now - v[0] > RATE_WINDOW_MS ? new long[] {now, 1} : new long[] {v[0], v[1] + 1});
        if (w[1] > RATE_LIMIT) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Try again in a minute.");
        if (hits.size() > 10_000) hits.entrySet().removeIf(e -> now - e.getValue()[0] > RATE_WINDOW_MS);
    }
}
