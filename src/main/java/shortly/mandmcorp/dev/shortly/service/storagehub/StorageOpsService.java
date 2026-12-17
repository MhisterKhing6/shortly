package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.CountBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.DecisionBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.IncidentActionBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.IncidentBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.OverrideBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.ResolveBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.ScanBody;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCount;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.CountStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.EventType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.IncidentStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageIncident;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePhoto;
import shortly.mandmcorp.dev.shortly.model.storage.StorageStaff;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;

/** Overrides (3.6), exceptions (3.7) and stock counts (3.8). */
@Service
public class StorageOpsService {

    private final StorageCore core;
    private final StorageAccess access;

    public StorageOpsService(StorageCore core, StorageAccess access) {
        this.core = core;
        this.access = access;
    }

    // ================= Overrides =================

    public List<StorageOverride> overrides(String status, String facilityId) {
        Caller c = access.require(Action.VIEW);
        Criteria cr = StorageAccess.scope(c, facilityId);
        if (status != null && !status.isBlank()) {
            try {
                cr = cr.and("status").is(OverrideStatus.valueOf(status.trim().toUpperCase()));
            } catch (IllegalArgumentException e) {
                throw new FieldValidationException("status", "Unknown status.");
            }
        }
        return core.mongo().find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "requestedAt")), StorageOverride.class);
    }

    /** A supervisor's own request is approved at once (they're requester and approver); anyone else's waits. */
    public StorageOverride requestOverride(OverrideBody body) {
        Caller c = access.require(Action.REQUEST_OVERRIDE);
        if (body == null || body.kind() == null) throw new FieldValidationException("kind", "Choose what you need approved.");
        Map<String, String> p = new LinkedHashMap<>();
        String reasonProblem = StorageRules.overrideReasonProblem(body.reason());
        if (reasonProblem != null) p.put("reason", reasonProblem);
        List<String> itemIds = body.itemIds() == null ? new ArrayList<>() : new ArrayList<>(new java.util.LinkedHashSet<>(body.itemIds()));
        StorageBooking booking = StorageRules.blank(body.bookingId()) ? null : core.booking(c, body.bookingId());
        String facilityId = booking == null ? null : booking.getFacilityId();
        for (String id : itemIds) {
            StorageItem i = core.item(c, id);
            if (booking == null) booking = core.mongo().findById(i.getBookingId(), StorageBooking.class);
            if (!Objects.equals(i.getBookingId(), booking.getId())) p.put("itemIds", "Choose items from one booking.");
            facilityId = i.getFacilityId();
        }
        boolean needsItems = body.kind() == OverrideKind.LIFT_HOLD || body.kind() == OverrideKind.REVERSE_RELEASE;
        if (needsItems && itemIds.isEmpty()) p.put("itemIds", "Choose the items.");
        if (booking == null && body.kind() != OverrideKind.DELETE_REQUEST) p.put("bookingId", "Choose the booking.");
        if (!p.isEmpty()) throw new FieldValidationException(p);
        long now = System.currentTimeMillis();
        boolean selfApproved = canDecide(c, body.kind());
        StorageOverride o = core.mongo().insert(StorageOverride.builder()
                .companyId(c.companyId()).facilityId(facilityId).kind(body.kind())
                .bookingId(booking == null ? null : booking.getId()).bookingRef(booking == null ? null : booking.getRef()).itemIds(itemIds).reason(body.reason().trim())
                .status(selfApproved ? OverrideStatus.APPROVED : OverrideStatus.PENDING)
                .requestedAt(now).requestedById(c.id()).requestedByName(c.name())
                .decidedAt(selfApproved ? now : null).decidedById(selfApproved ? c.id() : null).decidedByName(selfApproved ? c.name() : null)
                .note(selfApproved ? "Approved by the requester (supervisor)" : null)
                .build());
        core.audit(c, selfApproved ? "OVERRIDE_REQUESTED_AND_APPROVED" : "OVERRIDE_REQUESTED",
                booking == null ? o.getId() : booking.getRef(), o.getKind() + ": " + o.getReason(), facilityId);
        if (!selfApproved) notifySupervisors(c.companyId(), facilityId, false,
                "Approval needed (" + o.getKind() + ") from " + c.name() + (booking == null ? "" : " on " + booking.getRef()) + ".");
        return o;
    }

    private static boolean canDecide(Caller c, OverrideKind kind) {
        if (kind == OverrideKind.DELETE_REQUEST) return c.roles().contains(StorageRole.ADMIN);
        return c.can(Action.DECIDE_OVERRIDE);
    }

    public StorageOverride decide(String id, DecisionBody body) {
        Caller c = access.require(Action.VIEW);
        StorageOverride o = core.find(c, id, StorageOverride.class, "Request");
        if (o.getFacilityId() != null) StorageAccess.requireFacility(c, o.getFacilityId());
        if (!canDecide(c, o.getKind())) {
            throw StorageAccess.forbidden(o.getKind() == OverrideKind.DELETE_REQUEST ? "Only a storage admin can decide a deletion request."
                    : StorageRules.refusal(Action.DECIDE_OVERRIDE));
        }
        if (Objects.equals(o.getRequestedById(), c.id())) throw StorageAccess.forbidden("Someone else must approve your own request.");
        if (body == null || body.approve() == null) throw new FieldValidationException("approve", "Approve or reject the request.");
        String note = body.note() == null ? null : body.note().trim();
        if (!body.approve() && (note == null || note.length() < 5)) throw new FieldValidationException("note", "Say why you're rejecting it (at least 5 characters).");
        StorageOverride done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(o.getId()).and("status").is(OverrideStatus.PENDING)),
                new Update().set("status", body.approve() ? OverrideStatus.APPROVED : OverrideStatus.REJECTED)
                        .set("decidedAt", System.currentTimeMillis()).set("decidedById", c.id()).set("decidedByName", c.name()).set("note", note),
                FindAndModifyOptions.options().returnNew(true), StorageOverride.class);
        if (done == null) throw StorageCore.conflict("This request was already decided.");
        core.audit(c, body.approve() ? "OVERRIDE_APPROVED" : "OVERRIDE_REJECTED", o.getId(), o.getKind() + (note == null ? "" : ": " + note), o.getFacilityId());
        return done;
    }

    // ================= Exceptions =================

    public List<StorageIncident> incidents(String facilityId, String status, String category) {
        Caller c = access.require(Action.VIEW);
        Criteria cr = StorageAccess.scope(c, facilityId);
        if (status != null && !status.isBlank()) {
            if ("ACTIVE".equalsIgnoreCase(status)) cr = cr.and("status").in(IncidentStatus.OPEN, IncidentStatus.INVESTIGATING);
            else {
                try {
                    cr = cr.and("status").is(IncidentStatus.valueOf(status.trim().toUpperCase()));
                } catch (IllegalArgumentException e) {
                    throw new FieldValidationException("status", "Unknown status.");
                }
            }
        }
        if (category != null && !category.isBlank()) cr = cr.and("category").is(category.trim().toUpperCase());
        return core.mongo().find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "openedAt")), StorageIncident.class);
    }

    public StorageIncident incident(String id) {
        Caller c = access.require(Action.VIEW);
        StorageIncident i = core.find(c, id, StorageIncident.class, "Exception");
        StorageAccess.requireFacility(c, i.getFacilityId());
        return i;
    }

    public StorageIncident open(IncidentBody body) {
        Caller c = access.require(Action.OPEN_EXCEPTION);
        if (body == null) throw new FieldValidationException("category", "Choose what went wrong.");
        Map<String, String> p = StorageRules.incidentProblems(body.category(), body.description(), body.itemIds(), body.bookingId());
        if (!p.isEmpty()) throw new FieldValidationException(p);
        List<StorageItem> items = new ArrayList<>();
        for (String id : new java.util.LinkedHashSet<>(body.itemIds() == null ? List.<String>of() : body.itemIds())) items.add(core.item(c, id));
        StorageBooking booking = !StorageRules.blank(body.bookingId()) ? core.booking(c, body.bookingId())
                : core.mongo().findById(items.get(0).getBookingId(), StorageBooking.class);
        for (StorageItem i : items) {
            if (!Objects.equals(i.getBookingId(), booking.getId())) throw new FieldValidationException("itemIds", "All items must be from the same booking.");
            if (i.getOpenIncidentId() != null) {
                StorageIncident open = core.mongo().findById(i.getOpenIncidentId(), StorageIncident.class);
                throw StorageCore.conflict(i.getRef() + " already has an open exception" + (open == null ? "" : " (" + open.getRef() + ")") + ". Add to that one instead.");
            }
            if (StorageRules.TERMINAL.contains(i.getStatus()) && !"DISPUTED_COLLECTION".equalsIgnoreCase(body.category().trim())) {
                throw StorageCore.conflict(i.getRef() + ": This item isn't in storage.");
            }
        }
        List<String> evidence = evidence(c, body.evidencePhotoIds());
        String category = body.category().trim().toUpperCase();
        ItemStatus itemStatus = StorageRules.incidentItemStatus(category);
        Severity severity = StorageRules.incidentSeverity(category);
        long now = System.currentTimeMillis();
        StorageBooking b = booking;
        StorageIncident inc = core.inTransaction(() -> {
            StorageIncident created = core.mongo().insert(StorageIncident.builder()
                    .companyId(c.companyId()).facilityId(b.getFacilityId()).ref(StorageRules.incidentRef(core.nextSeq("incident", c.companyId())))
                    .category(category).description(body.description().trim()).itemIds(items.stream().map(StorageItem::getId).toList())
                    .itemRefs(items.stream().map(StorageItem::getRef).toList()).bookingId(b.getId()).bookingRef(b.getRef()).evidencePhotoIds(evidence).severity(severity).status(IncidentStatus.OPEN)
                    .openedAt(now).openedById(c.id()).openedByName(c.name())
                    .build());
            for (StorageItem i : items) {
                // A released item under dispute keeps its status; the exception is still linked to it.
                boolean held = StorageRules.HELD.contains(i.getStatus()) || i.getStatus() == ItemStatus.EXPECTED;
                Update u = new Update().set("openIncidentId", created.getId()).set("holdReason", created.getRef() + ": " + body.description().trim())
                        .set("updatedAt", now);
                if (held) u.set("status", itemStatus);
                StorageItem done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(i.getId()).and("openIncidentId").is(null)), u, StorageItem.class);
                if (done == null) throw StorageCore.conflict(i.getRef() + " already has an open exception. Add to that one instead.");
                core.event(c, i, EventType.EXCEPTION_OPENED, i.getLocationId(), i.getLocationId(), i.getStatus(), held ? itemStatus : i.getStatus(),
                        created.getRef() + " " + category + ": " + body.description().trim(), null);
            }
            for (String ph : evidence) core.mongo().updateFirst(new Query(Criteria.where("_id").is(ph)), new Update().set("incidentId", created.getId()), StoragePhoto.class);
            return created;
        });
        core.refreshBooking(b);
        core.audit(c, "EXCEPTION_OPENED", inc.getRef(), category + " (" + severity + ") on " + b.getRef() + ": " + inc.getDescription(), b.getFacilityId());
        notifySupervisors(c.companyId(), b.getFacilityId(), severity == Severity.HIGH,
                "Exception " + inc.getRef() + " (" + severity + "): " + category.toLowerCase().replace('_', ' ') + " on " + b.getRef() + ".");
        return inc;
    }

    private List<String> evidence(Caller c, List<String> ids) {
        if (ids == null || ids.isEmpty()) return new ArrayList<>();
        List<StoragePhoto> found = core.photos().usable(c.companyId(), ids);
        if (found.size() != new HashSet<>(ids).size()) throw new FieldValidationException("evidencePhotoIds", "A photo wasn't uploaded. Take it again.");
        return new ArrayList<>(new java.util.LinkedHashSet<>(ids));
    }

    public StorageIncident action(String id, IncidentActionBody body) {
        Caller c = access.require(Action.OPEN_EXCEPTION);
        StorageIncident inc = incident(id);
        if (inc.getStatus() == IncidentStatus.RESOLVED || inc.getStatus() == IncidentStatus.CLOSED) throw StorageCore.conflict(inc.getRef() + " is already resolved.");
        if (body == null || body.note() == null || body.note().trim().length() < 5) throw new FieldValidationException("note", "Describe what was done (at least 5 characters).");
        IncidentStatus newStatus = null;
        if (body.status() != null && !body.status().isBlank()) {
            if (!"INVESTIGATING".equalsIgnoreCase(body.status().trim())) throw new FieldValidationException("status", "Only INVESTIGATING can be set here.");
            newStatus = IncidentStatus.INVESTIGATING;
        }
        List<String> evidence = evidence(c, body.evidencePhotoIds());
        StorageIncident.Action a = StorageIncident.Action.builder().at(System.currentTimeMillis()).byId(c.id()).byName(c.name())
                .note(body.note().trim()).evidencePhotoIds(evidence).status(newStatus).build();
        Update u = new Update().push("actions", a);
        if (!evidence.isEmpty()) u.push("evidencePhotoIds").each(evidence.toArray());
        if (newStatus != null) u.set("status", newStatus);
        StorageIncident done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(inc.getId())), u,
                FindAndModifyOptions.options().returnNew(true), StorageIncident.class);
        core.audit(c, "EXCEPTION_ACTION", inc.getRef(), body.note().trim(), inc.getFacilityId());
        return done;
    }

    public StorageIncident resolve(String id, ResolveBody body) {
        Caller c = access.require(Action.RESOLVE_EXCEPTION);
        StorageIncident inc = incident(id);
        if (inc.getStatus() == IncidentStatus.RESOLVED || inc.getStatus() == IncidentStatus.CLOSED) throw StorageCore.conflict(inc.getRef() + " is already resolved.");
        if (body == null) throw new FieldValidationException("resolution", "Say how it was resolved.");
        Map<String, String> p = StorageRules.resolutionProblems(body.resolution(), body.itemStatus(), body.locationId());
        StorageLocation loc = null;
        if (p.isEmpty() && StorageRules.needsLocation(body.itemStatus())) {
            loc = core.location(c, body.locationId());
            if (!loc.getFacilityId().equals(inc.getFacilityId()) || !StorageRules.isStorable(loc.getKind()) || !loc.isActive()) {
                p.put("locationId", "Choose an open shelf or bay in this facility.");
            } else if (loc.getCapacity() != null && core.heldAt(loc.getId()) + inc.getItemIds().size() > loc.getCapacity()) {
                p.put("locationId", "That location is full.");
            }
        }
        if (!p.isEmpty()) throw new FieldValidationException(p);
        StorageLocation dest = loc;
        long now = System.currentTimeMillis();
        StorageIncident done = core.inTransaction(() -> {
            for (String itemId : inc.getItemIds()) {
                StorageItem i = core.mongo().findById(itemId, StorageItem.class);
                if (i == null) continue;
                boolean held = StorageRules.HELD.contains(i.getStatus()) || i.getStatus() == ItemStatus.EXPECTED;
                Update u = new Update().unset("openIncidentId").unset("holdReason").set("updatedAt", now);
                ItemStatus to = held ? body.itemStatus() : i.getStatus();
                String toLoc = i.getLocationId();
                if (held) {
                    u.set("status", to);
                    if (dest != null) { u.set("locationId", dest.getId()); toLoc = dest.getId(); }
                    else if (to == ItemStatus.DECLINED || to == ItemStatus.MISSING) { u.unset("locationId"); toLoc = null; }
                }
                core.mongo().updateFirst(new Query(Criteria.where("_id").is(i.getId())), u, StorageItem.class);
                core.event(c, i, EventType.EXCEPTION_RESOLVED, i.getLocationId(), toLoc, i.getStatus(), to,
                        inc.getRef() + ": " + body.resolution().trim(), null);
            }
            return core.mongo().findAndModify(new Query(Criteria.where("_id").is(inc.getId()).and("status").in(IncidentStatus.OPEN, IncidentStatus.INVESTIGATING)),
                    new Update().set("status", IncidentStatus.RESOLVED).set("resolution", body.resolution().trim())
                            .set("resolvedItemStatus", body.itemStatus().name()).set("resolvedAt", now)
                            .set("resolvedById", c.id()).set("resolvedByName", c.name()),
                    FindAndModifyOptions.options().returnNew(true), StorageIncident.class);
        });
        if (done == null) throw StorageCore.conflict(inc.getRef() + " is already resolved.");
        StorageBooking b = core.mongo().findById(inc.getBookingId(), StorageBooking.class);
        if (b != null) core.refreshBooking(b);
        core.audit(c, "EXCEPTION_RESOLVED", inc.getRef(), body.itemStatus() + ": " + body.resolution().trim(), inc.getFacilityId());
        return done;
    }

    /** An admin can close a resolved exception. */
    public StorageIncident close(String id) {
        Caller c = access.require(Action.CLOSE_EXCEPTION);
        StorageIncident inc = incident(id);
        StorageIncident done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(inc.getId()).and("status").is(IncidentStatus.RESOLVED)),
                new Update().set("status", IncidentStatus.CLOSED).set("closedAt", System.currentTimeMillis()).set("closedByName", c.name()),
                FindAndModifyOptions.options().returnNew(true), StorageIncident.class);
        if (done == null) throw StorageCore.conflict("Only a resolved exception can be closed.");
        core.audit(c, "EXCEPTION_CLOSED", inc.getRef(), null, inc.getFacilityId());
        return done;
    }

    /** In-app is the list of open exceptions and pending requests; HIGH ones also go by SMS to the facility's supervisors. */
    private void notifySupervisors(String companyId, String facilityId, boolean sms, String text) {
        if (!sms || facilityId == null) return;
        Set<String> phones = new HashSet<>();
        for (StorageStaff s : core.mongo().find(new Query(Criteria.where("companyId").is(companyId).and("active").is(true)
                .and("roles").in(StorageRole.SUPERVISOR.name(), StorageRole.ADMIN.name())), StorageStaff.class)) {
            boolean here = s.getRoles().contains(StorageRole.ADMIN) || s.getFacilityIds() == null || s.getFacilityIds().isEmpty()
                    || s.getFacilityIds().contains(facilityId);
            if (here && s.getPhone() != null) phones.add(s.getPhone());
        }
        if (phones.isEmpty()) {
            core.mongo().find(new Query(Criteria.where("companyId").is(companyId).and("role").is("ADMIN")), User.class)
                    .forEach(u -> phones.add(u.getPhoneNumber()));
        }
        phones.forEach(ph -> core.sms(ph, "Storage Hub: " + text));
    }

    // ================= Stock counts =================

    public List<StorageCount> counts(String facilityId) {
        Caller c = access.require(Action.VIEW);
        return core.mongo().find(new Query(StorageAccess.scope(c, facilityId)).with(Sort.by(Sort.Direction.DESC, "startedAt")), StorageCount.class);
    }

    public StorageCount count(String id) {
        Caller c = access.require(Action.VIEW);
        StorageCount cnt = core.find(c, id, StorageCount.class, "Count");
        StorageAccess.requireFacility(c, cnt.getFacilityId());
        return cnt;
    }

    public StorageCount startCount(CountBody body) {
        Caller c = access.require(Action.COUNT);
        if (body == null || StorageRules.blank(body.facilityId())) throw new FieldValidationException("facilityId", "Choose a facility.");
        StorageFacility f = core.facility(c, body.facilityId());
        if (body.locationIds() == null || body.locationIds().isEmpty()) throw new FieldValidationException("locationIds", "Choose at least one location.");
        Map<String, StorageLocation> locs = core.locationsOf(List.of(f.getId()));
        for (String id : body.locationIds()) if (!locs.containsKey(id)) throw new FieldValidationException("locationIds", "Choose locations in this facility.");
        List<String> scope = StorageCore.subtree(locs, body.locationIds());
        boolean overlap = core.mongo().exists(new Query(Criteria.where("facilityId").is(f.getId()).and("status").is(CountStatus.OPEN)
                .and("scopeLocationIds").in(scope)), StorageCount.class);
        if (overlap) throw StorageCore.conflict("Another count is already open for some of these locations. Finish it first.");
        List<StorageCount.Line> expected = core.mongo().find(new Query(Criteria.where("facilityId").is(f.getId())
                .and("locationId").in(scope).and("status").in(StorageRules.HELD)), StorageItem.class)
                .stream().map(i -> StorageCount.Line.builder().itemId(i.getId()).ref(i.getRef()).locationId(i.getLocationId()).build()).toList();
        StorageCount cnt = core.mongo().insert(StorageCount.builder()
                .companyId(c.companyId()).facilityId(f.getId()).locationIds(new ArrayList<>(body.locationIds())).scopeLocationIds(scope)
                .expectedItems(new ArrayList<>(expected)).expected(expected.size()).status(CountStatus.OPEN)
                .startedAt(System.currentTimeMillis()).startedById(c.id()).startedByName(c.name())
                .build());
        core.audit(c, "COUNT_STARTED", cnt.getId(), expected.size() + " items expected in " + body.locationIds().size() + " locations", f.getId());
        return cnt;
    }

    public record ScanResult(String ref, String note) {}

    public static class CountScan {
        @com.fasterxml.jackson.annotation.JsonUnwrapped public StorageCount count;
        public ScanResult last;
    }

    public CountScan scan(String id, ScanBody body) {
        Caller c = access.require(Action.COUNT);
        StorageCount cnt = count(id);
        if (cnt.getStatus() != CountStatus.OPEN) throw StorageCore.conflict("This count is finished.");
        if (body == null || StorageRules.blank(body.code())) throw new FieldValidationException("code", "Scan an item.");
        if (StorageRules.blank(body.locationId())) throw new FieldValidationException("locationId", "Choose the shelf you're counting.");
        Map<String, StorageLocation> locs = core.locationsOf(List.of(cnt.getFacilityId()));
        if (!locs.containsKey(body.locationId())) throw new FieldValidationException("locationId", "Choose a location in this facility.");
        StorageItem item = findByCode(c, body.code());
        if (item == null) throw new FieldValidationException("code", "No item matches that code.");
        String note = scanNote(cnt, item, body.locationId(), locs, core.facilityById(cnt.getFacilityId()));
        long now = System.currentTimeMillis();
        StorageCount.Line line = StorageCount.Line.builder().itemId(item.getId()).ref(item.getRef()).locationId(item.getLocationId())
                .foundLocationId(body.locationId()).at(now).byName(c.name()).note(note).build();
        core.mongo().updateFirst(new Query(Criteria.where("_id").is(cnt.getId())),
                new Update().pull("scans", new org.bson.Document("itemId", item.getId())), StorageCount.class);
        core.mongo().updateFirst(new Query(Criteria.where("_id").is(cnt.getId())), new Update().push("scans", line), StorageCount.class);
        if (Objects.equals(item.getCompanyId(), c.companyId())) {
            core.event(c, item, EventType.COUNTED, item.getLocationId(), body.locationId(), null, null,
                    "Stock count " + cnt.getId() + (note == null ? "" : ": " + note), null);
        }
        CountScan out = new CountScan();
        out.count = core.mongo().findById(cnt.getId(), StorageCount.class);
        out.last = new ScanResult(item.getRef(), note);
        return out;
    }

    private StorageItem findByCode(Caller c, String code) {
        StorageRules.Scan s = StorageRules.parseScan(code);
        Criteria cr = Criteria.where("companyId").is(c.companyId());
        return switch (s.kind()) {
            case ITEM_TOKEN -> core.mongo().findOne(new Query(cr.and("qrToken").is(s.value())), StorageItem.class);
            case ITEM_REF -> core.mongo().findOne(new Query(cr.and("ref").is(s.value())), StorageItem.class);
            default -> core.mongo().findOne(new Query(cr.and("ref").is(s.value().toUpperCase())), StorageItem.class);
        };
    }

    private static String scanNote(StorageCount cnt, StorageItem item, String foundAt, Map<String, StorageLocation> locs, StorageFacility f) {
        if (!Objects.equals(item.getFacilityId(), cnt.getFacilityId())) return "From another facility, shouldn't be here";
        if (item.getStatus() == ItemStatus.RELEASED) {
            return "Released" + (item.getReleasedAt() == null ? "" : " on " + StorageSms.date(item.getReleasedAt(), f)) + ", shouldn't be here";
        }
        if (item.getStatus() == ItemStatus.DECLINED) return "Declined at intake, shouldn't be here";
        boolean expected = cnt.getExpectedItems().stream().anyMatch(l -> l.getItemId().equals(item.getId()));
        if (!expected) return "Not in this count";
        if (!Objects.equals(item.getLocationId(), foundAt)) {
            return "Recorded on " + name(locs, item.getLocationId()) + ", found on " + name(locs, foundAt);
        }
        return null;
    }

    private static String name(Map<String, StorageLocation> locs, String id) {
        StorageLocation l = id == null ? null : locs.get(id);
        return l == null ? "no location" : l.getName();
    }

    /** Produces the report. Changes nothing else: staff move misplaced items and open exceptions themselves. */
    public StorageCount finish(String id) {
        Caller c = access.require(Action.COUNT);
        StorageCount cnt = count(id);
        if (cnt.getStatus() != CountStatus.OPEN) throw StorageCore.conflict("This count is already finished.");
        StorageCount.Report report = StorageRules.countDiscrepancies(cnt.getExpectedItems(), cnt.getScans());
        new StorageLabels(core).stampStatus(report);
        StorageCount done = core.mongo().findAndModify(new Query(Criteria.where("_id").is(cnt.getId()).and("status").is(CountStatus.OPEN)),
                new Update().set("status", CountStatus.FINISHED).set("finishedAt", System.currentTimeMillis()).set("finishedByName", c.name()).set("report", report),
                FindAndModifyOptions.options().returnNew(true), StorageCount.class);
        if (done == null) throw StorageCore.conflict("This count is already finished.");
        core.audit(c, "COUNT_FINISHED", cnt.getId(), "matched " + report.getMatched().size() + ", missing " + report.getMissing().size()
                + ", misplaced " + report.getMisplaced().size() + ", unexpected " + report.getUnexpected().size(), cnt.getFacilityId());
        return done;
    }
}
