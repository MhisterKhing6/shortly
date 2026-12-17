package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.CorrectionBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.MoveBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.ReceiveBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.ReverseReleaseBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.StatusBody;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.EventType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEvent;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePhoto;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;

/** Items (section 3.3). An item's location changes only by a move (BR-04); there's no PUT on items. */
@Service
public class StorageItemService {

    public static final int DEFAULT_SIZE = 50;
    public static final int MAX_SIZE = 5000;

    private final StorageCore core;
    private final StorageAccess access;
    private final StorageBookingService bookings;

    public StorageItemService(StorageCore core, StorageAccess access, StorageBookingService bookings) {
        this.core = core;
        this.access = access;
        this.bookings = bookings;
    }

    public static class ItemDetail {
        @JsonUnwrapped public StorageItem item;
        public List<StorageEvent> events;
    }

    // ================= Read =================

    public StorageBookingService.Page<StorageItem> list(String facilityId, String status, String locationId, String q,
                                                       boolean incomplete, Integer page, Integer size) {
        Caller c = access.require(Action.VIEW);
        int s = size == null ? DEFAULT_SIZE : size;
        if (s < 1 || s > MAX_SIZE) throw new FieldValidationException("size", "Ask for 1 to " + MAX_SIZE + " items.");
        int p = page == null || page < 1 ? 1 : page;
        Criteria cr = StorageAccess.scope(c, facilityId);
        if (status != null && !status.isBlank()) {
            if ("HELD".equalsIgnoreCase(status)) cr = cr.and("status").in(StorageRules.HELD);
            else {
                try {
                    cr = cr.and("status").is(ItemStatus.valueOf(status.trim().toUpperCase()));
                } catch (IllegalArgumentException e) {
                    throw new FieldValidationException("status", "Unknown item status.");
                }
            }
        }
        if (locationId != null && !locationId.isBlank()) {
            StorageLocation root = core.location(c, locationId);
            Map<String, StorageLocation> locs = core.locationsOf(List.of(root.getFacilityId()));
            cr = cr.and("locationId").in(StorageCore.subtree(locs, List.of(root.getId())));
        }
        if (q != null && !q.isBlank()) {
            String rx = Pattern.quote(q.trim());
            cr = cr.orOperator(Criteria.where("ref").regex(rx, "i"), Criteria.where("bookingRef").regex(rx, "i"),
                    Criteria.where("customerName").regex(rx, "i"), Criteria.where("description").regex(rx, "i"),
                    Criteria.where("sealNumber").is(q.trim()));
        }
        Query query = new Query(cr).with(Sort.by(Sort.Direction.DESC, "createdAt"));
        if (incomplete) {
            List<StorageItem> all = core.mongo().find(query.addCriteria(Criteria.where("status").in(StorageRules.HELD)), StorageItem.class)
                    .stream().filter(i -> !missingIntake(i, core.facilityById(i.getFacilityId())).isEmpty()).toList();
            int from = Math.min(all.size(), (p - 1) * s);
            return new StorageBookingService.Page<>(core.itemViews(all.subList(from, Math.min(all.size(), from + s))), all.size());
        }
        long total = core.mongo().count(query, StorageItem.class);
        List<StorageItem> rows = core.mongo().find(query.skip((long) (p - 1) * s).limit(s), StorageItem.class);
        return new StorageBookingService.Page<>(core.itemViews(rows), total);
    }

    /** What an item's intake is missing: location, overall photo, seal (where required) or label. */
    public static List<String> missingIntake(StorageItem i, StorageFacility f) {
        List<String> m = new ArrayList<>();
        if (!StorageRules.HELD.contains(i.getStatus())) return m;
        if (i.getLocationId() == null && i.getStatus() != ItemStatus.MISSING) m.add("location");
        if (i.getPhotos() == null || i.getPhotos().stream().noneMatch(p -> p.getKind() != null && p.getKind().name().equals("OVERALL"))) m.add("photo");
        if (StorageCore.policy(f).isSealRequired() && StorageRules.blank(i.getSealNumber())) m.add("seal");
        if (i.getLabelPrintedAt() == null) m.add("label");
        return m;
    }

    public ItemDetail detail(String id) {
        Caller c = access.require(Action.VIEW);
        return detail(core.item(c, id));
    }

    private ItemDetail detail(StorageItem i) {
        ItemDetail d = new ItemDetail();
        d.item = core.itemView(i);
        d.events = core.mongo().find(new Query(Criteria.where("itemId").is(i.getId())).with(Sort.by(Sort.Direction.DESC, "at")), StorageEvent.class);
        return d;
    }

    // ================= Receive (pre-booked EXPECTED items) =================

    public StorageItem receive(String id, ReceiveBody body) {
        Caller c = access.require(Action.RECEIVE);
        StorageItem i = core.item(c, id);
        if (i.getStatus() != ItemStatus.EXPECTED) throw StorageCore.conflict(i.getRef() + ": Already received.");
        if (body == null) throw new FieldValidationException("photos", "Take at least one photo of the whole item.");
        StorageFacility f = core.facilityById(i.getFacilityId());
        StoragePolicy policy = StorageCore.policy(f);
        List<StoragePhoto> photos = core.photos().usable(c.companyId(), body.getPhotoIds());
        Map<String, String> p = new LinkedHashMap<>();
        if (photos.size() != (body.getPhotoIds() == null ? 0 : body.getPhotoIds().size()) || photos.stream().anyMatch(ph -> ph.getItemId() != null)) {
            p.put("photos", "A photo wasn't uploaded or is already used. Take it again.");
        }
        String seal = body.getSealNumber() != null ? body.getSealNumber() : i.getSealNumber();
        p.putAll(StorageRules.itemProblems("", null, null, null, photos.stream().map(ph -> ph.getKind().name()).toList(), seal, policy));
        if (!StorageRules.blank(seal) && bookings.heldSeals(f.getId()).contains(seal.trim().toUpperCase())) {
            p.put("sealNumber", "This seal number is already on an item in storage.");
        }
        if (!p.isEmpty()) throw new FieldValidationException(p);
        long now = System.currentTimeMillis();
        core.inTransaction(() -> {
            StorageItem done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(i.getId()).and("status").is(ItemStatus.EXPECTED)),
                    new Update().set("status", ItemStatus.RECEIVED).set("condition", body.getCondition()).set("sealNumber", StorageBookingService.blankToNull(seal))
                            .push("photos").each(photos.stream().map(StoragePhotoService::ref).toArray())
                            .set("receivedAt", now).set("receivedById", c.id()).set("receivedByName", c.name()).set("updatedAt", now),
                    StorageItem.class);
            if (done == null) throw StorageCore.conflict(i.getRef() + ": Already received.");
            for (StoragePhoto ph : photos) bookings.claimPhoto(ph.getId(), i.getId());
            core.event(c, i, EventType.RECEIVED, null, null, ItemStatus.EXPECTED, ItemStatus.RECEIVED, null, null);
            for (StoragePhoto ph : photos) core.event(c, i, EventType.PHOTO_ADDED, ph.getKind().name() + " photo " + ph.getId());
            return done;
        });
        core.refreshBooking(core.mongo().findById(i.getBookingId(), StorageBooking.class));
        core.audit(c, "ITEM_RECEIVED", i.getRef(), photos.size() + " photos", i.getFacilityId());
        return core.itemView(core.mongo().findById(i.getId(), StorageItem.class));
    }

    // ================= Move =================

    public StorageItem move(String id, MoveBody body) {
        Caller c = access.require(Action.MOVE);
        StorageItem i = core.item(c, id);
        if (body == null || StorageRules.blank(body.toLocationId())) throw new FieldValidationException("toLocationId", "Choose where it goes.");
        StorageLocation dest = core.mongo().findOne(new Query(Criteria.where("_id").is(body.toLocationId()).and("companyId").is(c.companyId())), StorageLocation.class);
        if (dest == null) throw new FieldValidationException("toLocationId", "Choose a location in this facility.");
        String problem = StorageRules.moveProblem(i.getStatus(), i.getFacilityId(), i.getLocationId(), dest.getFacilityId(), dest.getId(),
                dest.getKind(), dest.isActive(), dest.getCapacity(), core.heldAt(dest.getId()));
        if (problem != null) throw new FieldValidationException("toLocationId", problem);
        if (!StorageRules.blank(body.scannedCode())) {
            StorageRules.Scan scan = StorageRules.parseScan(body.scannedCode());
            boolean match = scan.value().equals(dest.getQrToken()) || scan.value().equalsIgnoreCase(dest.getCode());
            if (!match) throw new FieldValidationException("toLocationId", "The scanned location doesn't match the one chosen.");
        }
        ItemStatus to = i.getStatus() == ItemStatus.RECEIVED ? ItemStatus.IN_STORAGE : i.getStatus();
        EventType type = i.getLocationId() == null ? EventType.PLACED : EventType.MOVED;
        String note = StorageBookingService.blankToNull(body.note());
        if (!StorageRules.blank(body.countId())) note = (note == null ? "" : note + "; ") + "during stock count " + body.countId();
        String finalNote = note;
        StorageItem moved = core.inTransaction(() -> {
            StorageItem done = core.mongo().findAndModify(
                    new Query(Criteria.where("_id").is(i.getId()).and("status").is(i.getStatus()).and("locationId").is(i.getLocationId())),
                    new Update().set("locationId", dest.getId()).set("status", to).set("updatedAt", System.currentTimeMillis()),
                    FindAndModifyOptions.options().returnNew(true), StorageItem.class);
            if (done == null) throw StorageCore.conflict(i.getRef() + ": The item changed while you were moving it. Scan it again.");
            core.event(c, i, type, i.getLocationId(), dest.getId(), i.getStatus(), to, finalNote, null);
            return done;
        });
        if (i.getStatus() != to) core.refreshBooking(core.mongo().findById(i.getBookingId(), StorageBooking.class));
        return core.itemView(moved);
    }

    // ================= Status =================

    public StorageItem status(String id, StatusBody body) {
        Caller c = access.require(Action.CHANGE_STATUS);
        StorageItem i = core.item(c, id);
        if (body == null || body.status() == null) throw new FieldValidationException("status", "Choose the new status.");
        if (body.reason() == null || body.reason().trim().length() < 5) throw new FieldValidationException("reason", "Give a reason (at least 5 characters).");
        if (i.getOpenIncidentId() != null) throw StorageCore.conflict(i.getRef() + ": This item has an open exception. Resolve the exception instead.");
        ItemStatus from = i.getStatus();
        ItemStatus to = body.status();
        if (!StorageRules.manualTransitionAllowed(from, to)) {
            throw StorageCore.conflict(i.getRef() + ": Can't change from " + label(from) + " to " + label(to) + ".");
        }
        if (StorageRules.needsLocation(to) && i.getLocationId() == null) {
            throw StorageCore.conflict(i.getRef() + ": Put the item on a shelf first.");
        }
        StorageOverride override = null;
        if (StorageRules.statusChangeNeedsSupervisor(from, to) && !c.supervisor()) {
            override = StorageRules.blank(body.overrideId()) ? null
                    : core.mongo().findOne(new Query(Criteria.where("_id").is(body.overrideId()).and("companyId").is(c.companyId())), StorageOverride.class);
            if (override == null || override.getStatus() != OverrideStatus.APPROVED || override.getKind() != OverrideKind.LIFT_HOLD
                    || !override.getItemIds().contains(i.getId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A supervisor must approve this. Ask for approval first.");
            }
        }
        StorageOverride used = override;
        StorageItem changed = core.inTransaction(() -> {
            Update u = new Update().set("status", to).set("updatedAt", System.currentTimeMillis());
            if (from == ItemStatus.ON_HOLD) u.unset("holdReason");
            if (to == ItemStatus.ON_HOLD) u.set("holdReason", body.reason().trim());
            if (to == ItemStatus.DECLINED || to == ItemStatus.RECEIVED && from == ItemStatus.ON_HOLD && i.getLocationId() == null) u.unset("locationId");
            StorageItem done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(i.getId()).and("status").is(from)), u,
                    FindAndModifyOptions.options().returnNew(true), StorageItem.class);
            if (done == null) throw StorageCore.conflict(i.getRef() + ": The item changed. Reload and try again.");
            if (used != null) bookings.useOverride(used, "status " + from + " -> " + to);
            core.event(c, i, EventType.STATUS_CHANGED, i.getLocationId(), to == ItemStatus.DECLINED ? null : i.getLocationId(), from, to,
                    body.reason().trim() + (used != null ? " (approval " + used.getId() + ")" : ""), null);
            return done;
        });
        core.refreshBooking(core.mongo().findById(i.getBookingId(), StorageBooking.class));
        core.audit(c, "STATUS_CHANGED", i.getRef(), from + " -> " + to + ": " + body.reason().trim(), i.getFacilityId());
        return core.itemView(changed);
    }

    private static String label(ItemStatus s) {
        return s == null ? "unknown" : s.name().toLowerCase().replace('_', ' ');
    }

    // ================= Photos =================

    public StorageItem addPhoto(String id, String photoId) {
        Caller c = access.require(Action.PHOTO);
        StorageItem i = core.item(c, id);
        List<StoragePhoto> ph = core.photos().usable(c.companyId(), photoId == null ? List.of() : List.of(photoId));
        if (ph.isEmpty()) throw new FieldValidationException("photoId", "The photo wasn't uploaded. Take it again.");
        StoragePhoto photo = ph.get(0);
        if (photo.getItemId() != null) throw StorageCore.conflict("That photo is already on an item.");
        StorageItem done = core.inTransaction(() -> {
            bookings.claimPhoto(photo.getId(), i.getId());
            StorageItem d = core.mongo().findAndModify(new Query(Criteria.where("_id").is(i.getId())),
                    new Update().push("photos", StoragePhotoService.ref(photo)).set("updatedAt", System.currentTimeMillis()),
                    FindAndModifyOptions.options().returnNew(true), StorageItem.class);
            core.event(c, i, EventType.PHOTO_ADDED, photo.getKind().name() + " photo " + photo.getId());
            return d;
        });
        return core.itemView(done);
    }

    // ================= Corrections (BR-08) =================

    public StorageEvent correct(String id, CorrectionBody body) {
        Caller c = access.require(Action.CORRECT);
        StorageItem i = core.item(c, id);
        if (body == null || StorageRules.blank(body.eventId())) throw new FieldValidationException("eventId", "Choose the record to correct.");
        if (body.note() == null || body.note().trim().length() < 10) throw new FieldValidationException("note", "Explain the correction (at least 10 characters).");
        StorageEvent wrong = core.mongo().findOne(new Query(Criteria.where("_id").is(body.eventId()).and("itemId").is(i.getId())), StorageEvent.class);
        if (wrong == null) throw new FieldValidationException("eventId", "That record isn't on this item.");
        StorageLocation real = null;
        if (!StorageRules.blank(body.locationId())) {
            real = core.location(c, body.locationId());
            if (!real.getFacilityId().equals(i.getFacilityId()) || !StorageRules.isStorable(real.getKind())) {
                throw new FieldValidationException("locationId", "Choose a shelf or bay in this facility.");
            }
            if (!StorageRules.HELD.contains(i.getStatus()) || i.getStatus() == ItemStatus.MISSING) {
                throw new FieldValidationException("locationId", "Only an item in storage can have its location corrected.");
            }
        }
        StorageLocation finalReal = real;
        StorageEvent ev = core.inTransaction(() -> {
            if (finalReal != null && !Objects.equals(finalReal.getId(), i.getLocationId())) {
                ItemStatus to = i.getStatus() == ItemStatus.RECEIVED ? ItemStatus.IN_STORAGE : i.getStatus();
                core.mongo().updateFirst(new Query(Criteria.where("_id").is(i.getId())),
                        new Update().set("locationId", finalReal.getId()).set("status", to).set("updatedAt", System.currentTimeMillis()), StorageItem.class);
                return core.event(c, i, EventType.CORRECTION, i.getLocationId(), finalReal.getId(), i.getStatus(), to, body.note().trim(), wrong.getId());
            }
            return core.event(c, i, EventType.CORRECTION, null, null, null, null, body.note().trim(), wrong.getId());
        });
        core.audit(c, "CORRECTION", i.getRef(), "Corrects " + wrong.getType() + " " + wrong.getId() + ": " + body.note().trim(), i.getFacilityId());
        return ev;
    }

    // ================= Reverse a release =================

    public StorageItem reverseRelease(String id, ReverseReleaseBody body) {
        Caller c = access.require(Action.REVERSE_RELEASE);
        StorageItem i = core.item(c, id);
        if (body == null || body.reason() == null || body.reason().trim().length() < 10) {
            throw new FieldValidationException("reason", "Explain why (at least 10 characters).");
        }
        if (i.getStatus() != ItemStatus.RELEASED) throw StorageCore.conflict(i.getRef() + ": This item isn't released.");
        StorageOverride o = StorageRules.blank(body.overrideId()) ? null
                : core.mongo().findOne(new Query(Criteria.where("_id").is(body.overrideId()).and("companyId").is(c.companyId())), StorageOverride.class);
        if (o == null || o.getStatus() != OverrideStatus.APPROVED || o.getKind() != OverrideKind.REVERSE_RELEASE || !o.getItemIds().contains(i.getId())) {
            throw StorageCore.conflict("That approval isn't valid any more.");
        }
        StorageItem done = core.inTransaction(() -> {
            StorageItem d = core.mongo().findAndModify(new Query(Criteria.where("_id").is(i.getId()).and("status").is(ItemStatus.RELEASED)),
                    new Update().set("status", ItemStatus.RECEIVED).unset("locationId").unset("releasedAt").unset("releasedToName")
                            .set("updatedAt", System.currentTimeMillis()),
                    FindAndModifyOptions.options().returnNew(true), StorageItem.class);
            if (d == null) throw StorageCore.conflict(i.getRef() + ": This item isn't released.");
            bookings.useOverride(o, "reverse release of " + i.getRef());
            core.event(c, i, EventType.RELEASE_REVERSED, null, null, ItemStatus.RELEASED, ItemStatus.RECEIVED,
                    body.reason().trim() + " (approval " + o.getId() + ")", null);
            return d;
        });
        core.refreshBooking(core.mongo().findById(i.getBookingId(), StorageBooking.class));
        core.audit(c, "RELEASE_REVERSED", i.getRef(), body.reason().trim() + " (approval " + o.getId() + ")", i.getFacilityId());
        return core.itemView(done);
    }

    // ================= Labels =================

    public Map<String, Integer> labelsPrinted(List<String> itemIds) {
        Caller c = access.require(Action.LABEL);
        if (itemIds == null || itemIds.isEmpty()) throw new FieldValidationException("itemIds", "Choose the items.");
        long now = System.currentTimeMillis();
        int n = 0;
        for (String id : new java.util.LinkedHashSet<>(itemIds)) {
            StorageItem i = core.item(c, id);
            core.mongo().updateFirst(new Query(Criteria.where("_id").is(i.getId())), new Update().set("labelPrintedAt", now), StorageItem.class);
            core.event(c, i, EventType.LABEL_PRINTED, null);
            n++;
        }
        return Map.of("count", n);
    }
}
