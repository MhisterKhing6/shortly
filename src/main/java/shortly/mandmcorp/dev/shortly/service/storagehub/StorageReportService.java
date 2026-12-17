package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.ExportBody;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.storage.StorageAudit;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCustomer;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.DueState;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.IncidentStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PaymentMethod;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEvent;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageIncident;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePayment;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/** Dashboard and lookup (3.1), reports, exports and the audit log (3.9). */
@Service
public class StorageReportService {

    public static final int AUDIT_PAGE = 50;
    public static final int MAX_EXPORT_ROWS = 5000;

    private final StorageCore core;
    private final StorageAccess access;
    private final StorageBookingService bookings;

    public StorageReportService(StorageCore core, StorageAccess access, StorageBookingService bookings) {
        this.core = core;
        this.access = access;
        this.bookings = bookings;
    }

    // ================= Dashboard =================

    public record LocationLoad(String locationId, String code, String name, String path, int items, Integer capacity) {}

    public record Incomplete(String itemId, String ref, String bookingRef, List<String> missing) {}

    public record Dashboard(Map<String, Object> kpis, List<LocationLoad> byLocation, List<StorageEvent> recentMovements,
                            List<StorageBooking> dueBookings, List<Incomplete> incomplete) {}

    public Dashboard dashboard(String facilityId) {
        Caller c = access.require(Action.VIEW);
        Criteria scope = StorageAccess.scope(c, facilityId);
        Map<String, StorageFacility> facilities = new HashMap<>();
        core.mongo().find(new Query(scopeOnId(c, facilityId)), StorageFacility.class).forEach(f -> facilities.put(f.getId(), f));
        ZoneId zone = facilities.size() == 1 ? StorageCore.zone(facilities.values().iterator().next()) : StorageRules.DEFAULT_ZONE;
        long startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();

        List<StorageItem> held = core.mongo().find(new Query(Criteria.where("status").in(StorageRules.HELD)).addCriteria(scope), StorageItem.class);
        Map<String, Object> k = new LinkedHashMap<>();
        k.put("held", held.size());
        k.put("receivedToday", core.mongo().count(new Query(StorageAccess.scope(c, facilityId).and("receivedAt").gte(startOfDay)), StorageItem.class));
        k.put("releasedToday", core.mongo().count(new Query(StorageAccess.scope(c, facilityId).and("releasedAt").gte(startOfDay)), StorageItem.class));
        k.put("readyForCollection", held.stream().filter(i -> i.getStatus() == ItemStatus.READY_FOR_COLLECTION).count());

        List<StorageBooking> open = core.bookingViews(c, core.mongo().find(new Query(StorageAccess.scope(c, facilityId)
                .and("status").in(BookingStatus.ACTIVE, BookingStatus.PART_RELEASED)), StorageBooking.class));
        k.put("dueSoon", open.stream().filter(b -> b.getDueState() == DueState.SOON || b.getDueState() == DueState.DUE_TODAY).count());
        k.put("overdue", open.stream().filter(b -> b.getDueState() == DueState.OVERDUE).count());
        k.put("uncollected", open.stream().filter(b -> b.getDueState() == DueState.ABANDONED).count());
        k.put("onHold", held.stream().filter(i -> i.getStatus() == ItemStatus.ON_HOLD).count());
        k.put("missing", held.stream().filter(i -> i.getStatus() == ItemStatus.MISSING).count());
        k.put("damaged", held.stream().filter(i -> i.getStatus() == ItemStatus.DAMAGED_REVIEW).count());

        List<Incomplete> incomplete = new ArrayList<>();
        for (StorageItem i : held) {
            List<String> missing = StorageItemService.missingIntake(i, facilities.get(i.getFacilityId()));
            if (!missing.isEmpty()) incomplete.add(new Incomplete(i.getId(), i.getRef(), i.getBookingRef(), missing));
        }
        k.put("incompleteIntake", incomplete.size());
        k.put("openExceptions", core.mongo().count(new Query(StorageAccess.scope(c, facilityId)
                .and("status").in(IncidentStatus.OPEN, IncidentStatus.INVESTIGATING)), StorageIncident.class));
        k.put("pendingOverrides", c.can(Action.DECIDE_OVERRIDE) ? core.mongo().count(new Query(StorageAccess.scope(c, facilityId)
                .and("status").is(OverrideStatus.PENDING).and("requestedById").ne(c.id())), StorageOverride.class) : 0);

        List<StorageLocation> locs = core.mongo().find(new Query(scope), StorageLocation.class);
        Map<String, StorageLocation> byId = new HashMap<>();
        locs.forEach(l -> byId.put(l.getId(), l));
        Map<String, Integer> counts = new HashMap<>();
        held.forEach(i -> { if (i.getLocationId() != null) counts.merge(i.getLocationId(), 1, Integer::sum); });
        List<LocationLoad> loads = new ArrayList<>();
        int capacity = 0;
        boolean anyCapacity = false;
        for (StorageLocation l : locs) {
            if (!StorageRules.isStorable(l.getKind()) || !l.isActive()) continue;
            if (l.getCapacity() != null) { capacity += l.getCapacity(); anyCapacity = true; }
            loads.add(new LocationLoad(l.getId(), l.getCode(), l.getName(), StorageCore.path(byId, l.getId()), counts.getOrDefault(l.getId(), 0), l.getCapacity()));
        }
        loads.sort(Comparator.comparing(LocationLoad::code, Comparator.nullsLast(String::compareTo)));
        k.put("capacity", anyCapacity ? capacity : null);

        List<StorageEvent> recent = core.mongo().find(new Query(StorageAccess.scope(c, facilityId)).with(Sort.by(Sort.Direction.DESC, "at")).limit(15), StorageEvent.class);
        List<StorageBooking> due = open.stream().filter(b -> b.getDueState() != null && b.getDueState() != DueState.OK)
                .sorted(Comparator.comparingInt((StorageBooking b) -> StorageRules.urgency(b.getDueState())).thenComparing(StorageBooking::getDueAt))
                .toList();
        return new Dashboard(k, loads, recent, due, incomplete);
    }

    private static Criteria scopeOnId(Caller c, String facilityId) {
        Criteria cr = Criteria.where("companyId").is(c.companyId());
        List<String> f = StorageAccess.facilityFilter(c, facilityId);
        return f == null ? cr : cr.and("_id").in(f);
    }

    // ================= Lookup =================

    public record LookupResult(String match, StorageItem item, StorageBooking booking, StorageLocation location,
                               StorageCustomer customer, List<StorageBooking> bookings) {}

    /** Behind every scan box: item, then location, then booking ref, then phone, then anything else. */
    public LookupResult lookup(String q, String facilityId) {
        Caller c = access.require(Action.VIEW);
        if (q == null || q.trim().length() < 3) throw new FieldValidationException("q", "Type at least 3 characters.");
        StorageRules.Scan s = StorageRules.parseScan(q);
        Criteria company = Criteria.where("companyId").is(c.companyId());

        // 1. Item
        StorageItem item = switch (s.kind()) {
            case ITEM_TOKEN -> core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId()).and("qrToken").is(s.value())), StorageItem.class);
            case ITEM_REF -> core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId()).and("ref").is(s.value())), StorageItem.class);
            default -> null;
        };
        if (item != null) {
            StorageAccess.requireFacility(c, item.getFacilityId());
            core.audit(c, "LOOKUP", item.getRef(), "Item lookup", item.getFacilityId());
            StorageBooking b = core.bookingViews(c, new ArrayList<>(List.of(core.mongo().findById(item.getBookingId(), StorageBooking.class)))).get(0);
            return new LookupResult("ITEM", core.itemView(item), b, null, null, null);
        }

        // 2. Location
        StorageLocation loc = null;
        if (s.kind() == StorageRules.ScanKind.LOCATION_TOKEN) {
            loc = core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId()).and("qrToken").is(s.value())), StorageLocation.class);
        } else if (s.kind() == StorageRules.ScanKind.TEXT) {
            Criteria lc = Criteria.where("companyId").is(c.companyId()).and("code").is(s.value().toUpperCase());
            List<String> f = StorageAccess.facilityFilter(c, facilityId);
            if (f != null) lc = lc.and("facilityId").in(f);
            loc = core.mongo().findOne(new Query(lc), StorageLocation.class);
        }
        if (loc != null) {
            StorageAccess.requireFacility(c, loc.getFacilityId());
            loc.setItemCount(core.heldAt(loc.getId()));
            loc.setPath(StorageCore.path(core.locationsOf(List.of(loc.getFacilityId())), loc.getId()));
            return new LookupResult("LOCATION", null, null, loc, null, null);
        }

        // 3. Booking ref
        if (s.kind() == StorageRules.ScanKind.BOOKING_REF) {
            StorageBooking b = core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId()).and("ref").is(s.value())), StorageBooking.class);
            if (b != null) {
                StorageAccess.requireFacility(c, b.getFacilityId());
                return new LookupResult("BOOKING", null, core.bookingViews(c, new ArrayList<>(List.of(b))).get(0), null, null, null);
            }
        }

        // 4. Phone
        if (StorageRules.validGhanaPhone(s.value())) {
            String phone = PhoneNumberUtils.normalizeGhana(s.value());
            core.audit(c, "LOOKUP_PHONE", StorageRules.maskPhone(phone), "Phone lookup", facilityId);
            StorageCustomer cu = core.mongo().findOne(new Query(Criteria.where("companyId").is(c.companyId()).and("phone").is(phone)), StorageCustomer.class);
            if (cu == null) return none();
            return new LookupResult("CUSTOMER", null, null, null, StorageCore.mask(c, cu), bookingsOf(c, facilityId, List.of(cu.getId())));
        }

        // 5. Student ID, name or part of a booking ref
        String text = s.value();
        List<StorageCustomer> customers = core.mongo().find(new Query(new Criteria().andOperator(company,
                new Criteria().orOperator(Criteria.where("studentId").is(text), Criteria.where("name").regex(Pattern.quote(text), "i")))).limit(50),
                StorageCustomer.class);
        List<String> ids = new ArrayList<>(customers.stream().map(StorageCustomer::getId).toList());
        List<StorageBooking> found = new ArrayList<>(bookingsOf(c, facilityId, ids));
        Criteria refPart = StorageAccess.scope(c, facilityId).and("ref").regex(Pattern.quote(text), "i");
        for (StorageBooking b : core.mongo().find(new Query(refPart).limit(50), StorageBooking.class)) {
            if (found.stream().noneMatch(x -> x.getId().equals(b.getId()))) found.add(core.bookingViews(c, new ArrayList<>(List.of(b))).get(0));
        }
        if (found.isEmpty() && customers.isEmpty()) return none();
        StorageCustomer one = customers.size() == 1 ? StorageCore.mask(c, customers.get(0)) : null;
        return new LookupResult("CUSTOMER", null, null, null, one, found);
    }

    private static LookupResult none() {
        return new LookupResult("NONE", null, null, null, null, List.of());
    }

    private List<StorageBooking> bookingsOf(Caller c, String facilityId, List<String> customerIds) {
        if (customerIds.isEmpty()) return List.of();
        return core.bookingViews(c, core.mongo().find(new Query(StorageAccess.scope(c, facilityId).and("customerId").in(customerIds))
                .with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(100), StorageBooking.class));
    }

    public List<StorageCustomer> customers(String q) {
        Caller c = access.require(Action.VIEW);
        if (q == null || q.trim().length() < 3) throw new FieldValidationException("q", "Type at least 3 characters.");
        List<String> ids = bookings.customerIds(c.companyId(), q.trim());
        if (ids.isEmpty()) return List.of();
        return core.mongo().find(new Query(Criteria.where("_id").in(ids)).with(Sort.by("name")).limit(50), StorageCustomer.class)
                .stream().map(cu -> StorageCore.mask(c, cu)).toList();
    }

    // ================= Reports =================

    public record Column(String key, String label) {}

    public record ReportResult(String kind, List<Column> columns, List<Map<String, Object>> rows, Map<String, Object> summary) {}

    public ReportResult report(String kind, String facilityId, Long from, Long to) {
        Caller c = access.require(Action.REPORTS);
        long now = System.currentTimeMillis();
        long f = from == null ? 0 : from;
        long t = to == null ? now : to;
        Map<String, StorageLocation> locs = new HashMap<>();
        core.mongo().find(new Query(StorageAccess.scope(c, facilityId)), StorageLocation.class).forEach(l -> locs.put(l.getId(), l));
        Map<String, String> facilityNames = new HashMap<>();
        core.mongo().find(new Query(scopeOnId(c, facilityId)), StorageFacility.class).forEach(x -> facilityNames.put(x.getId(), x.getName()));
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        List<Column> cols;
        switch (kind == null ? "" : kind) {
            case "reconciliation" -> {
                cols = List.of(new Column("facility", "Facility"), new Column("location", "Location"), new Column("status", "Status"), new Column("items", "Items"));
                Map<String, Integer> groups = new LinkedHashMap<>();
                List<StorageItem> held = core.mongo().find(new Query(StorageAccess.scope(c, facilityId).and("status").in(StorageRules.HELD)), StorageItem.class);
                for (StorageItem i : held) groups.merge(i.getFacilityId() + "|" + i.getLocationId() + "|" + i.getStatus(), 1, Integer::sum);
                groups.forEach((key, n) -> {
                    String[] parts = key.split("\\|");
                    rows.add(row("facility", facilityNames.get(parts[0]), "location", "null".equals(parts[1]) ? "(no location)" : StorageCore.path(locs, parts[1]),
                            "status", parts[2], "items", n));
                });
                summary.put("held", held.size());
            }
            case "custody" -> {
                cols = List.of(new Column("at", "Time"), new Column("itemRef", "Item"), new Column("type", "Event"), new Column("by", "Staff"),
                        new Column("from", "From"), new Column("to", "To"), new Column("note", "Note"));
                List<StorageEvent> events = core.mongo().find(new Query(StorageAccess.scope(c, facilityId).and("at").gte(f).lte(t))
                        .with(Sort.by("at")).limit(MAX_EXPORT_ROWS), StorageEvent.class);
                Map<String, Integer> byStaff = new LinkedHashMap<>();
                for (StorageEvent e : events) {
                    rows.add(row("at", e.getAt(), "itemRef", e.getItemRef(), "type", e.getType(), "by", e.getByName(),
                            "from", StorageCore.path(locs, e.getFromLocationId()), "to", StorageCore.path(locs, e.getToLocationId()), "note", e.getNote()));
                    byStaff.merge(e.getByName(), 1, Integer::sum);
                }
                summary.put("events", events.size());
                summary.put("byStaff", byStaff);
            }
            case "exceptions" -> {
                cols = List.of(new Column("ref", "Ref"), new Column("category", "Category"), new Column("severity", "Severity"), new Column("status", "Status"),
                        new Column("openedAt", "Opened"), new Column("resolvedAt", "Resolved"), new Column("ageDays", "Age (days)"), new Column("description", "Description"));
                List<StorageIncident> list = core.mongo().find(new Query(StorageAccess.scope(c, facilityId).and("openedAt").gte(f).lte(t)).with(Sort.by("openedAt")), StorageIncident.class);
                Map<String, Integer> byCategory = new LinkedHashMap<>();
                long resolvedMs = 0;
                int resolved = 0;
                for (StorageIncident i : list) {
                    long end = i.getResolvedAt() == null ? now : i.getResolvedAt();
                    rows.add(row("ref", i.getRef(), "category", i.getCategory(), "severity", i.getSeverity(), "status", i.getStatus(),
                            "openedAt", i.getOpenedAt(), "resolvedAt", i.getResolvedAt(), "ageDays", (end - i.getOpenedAt()) / StorageRules.DAY_MS,
                            "description", i.getDescription()));
                    byCategory.merge(i.getCategory(), 1, Integer::sum);
                    if (i.getResolvedAt() != null) { resolved++; resolvedMs += i.getResolvedAt() - i.getOpenedAt(); }
                }
                summary.put("total", list.size());
                summary.put("open", list.stream().filter(i -> i.getStatus() == IncidentStatus.OPEN || i.getStatus() == IncidentStatus.INVESTIGATING).count());
                summary.put("byCategory", byCategory);
                summary.put("averageHoursToResolve", resolved == 0 ? null : StorageRules.round2(resolvedMs / (double) resolved / 3_600_000));
            }
            case "occupancy" -> {
                cols = List.of(new Column("location", "Location"), new Column("code", "Code"), new Column("items", "Items"),
                        new Column("capacity", "Capacity"), new Column("fill", "Fill %"));
                Map<String, Integer> counts = new HashMap<>();
                core.mongo().find(new Query(StorageAccess.scope(c, facilityId).and("status").in(StorageRules.HELD)), StorageItem.class)
                        .forEach(i -> { if (i.getLocationId() != null) counts.merge(i.getLocationId(), 1, Integer::sum); });
                int items = 0;
                int cap = 0;
                for (StorageLocation l : locs.values().stream().sorted(Comparator.comparing(StorageLocation::getCode)).toList()) {
                    if (!StorageRules.isStorable(l.getKind())) continue;
                    int n = counts.getOrDefault(l.getId(), 0);
                    items += n;
                    if (l.getCapacity() != null) cap += l.getCapacity();
                    rows.add(row("location", StorageCore.path(locs, l.getId()), "code", l.getCode(), "items", n, "capacity", l.getCapacity(),
                            "fill", l.getCapacity() == null ? null : StorageRules.round2(100.0 * n / l.getCapacity())));
                }
                summary.put("items", items);
                summary.put("capacity", cap == 0 ? null : cap);
            }
            case "revenue" -> {
                cols = List.of(new Column("method", "Method"), new Column("count", "Payments"), new Column("amount", "Amount (GHS)"));
                List<StoragePayment> pays = core.mongo().find(new Query(StorageAccess.scope(c, facilityId).and("at").gte(f).lte(t)), StoragePayment.class);
                Map<PaymentMethod, double[]> by = new LinkedHashMap<>();
                for (StoragePayment p : pays) {
                    double[] a = by.computeIfAbsent(p.getMethod(), m -> new double[2]);
                    a[0]++;
                    a[1] += p.getAmount();
                }
                by.forEach((m, a) -> rows.add(row("method", m, "count", (int) a[0], "amount", StorageRules.round2(a[1]))));
                double received = pays.stream().filter(p -> p.getMethod() == PaymentMethod.CASH || p.getMethod() == PaymentMethod.MOMO || p.getMethod() == PaymentMethod.CARD)
                        .mapToDouble(StoragePayment::getAmount).sum();
                double refunds = pays.stream().filter(p -> p.getMethod() == PaymentMethod.REFUND).mapToDouble(StoragePayment::getAmount).sum();
                List<StorageBooking> open = core.bookingViews(c, core.mongo().find(new Query(StorageAccess.scope(c, facilityId)
                        .and("status").in(BookingStatus.ACTIVE, BookingStatus.PART_RELEASED, BookingStatus.CLOSED)), StorageBooking.class));
                double outstanding = open.stream().mapToDouble(b -> Math.max(0, b.getFeesDue() - b.getPaid())).sum();
                summary.put("received", StorageRules.round2(received));
                summary.put("refunds", StorageRules.round2(refunds));
                summary.put("net", StorageRules.round2(received - refunds));
                summary.put("outstanding", StorageRules.round2(outstanding));
            }
            default -> throw new FieldValidationException("kind", "Choose reconciliation, custody, exceptions, occupancy or revenue.");
        }
        return new ReportResult(kind, cols, rows, summary);
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1] instanceof Enum<?> e ? e.name() : kv[i + 1]);
        return m;
    }

    /** Called before every CSV download: refuses users who can't export, and records who exported what. */
    public Map<String, Boolean> export(ExportBody body) {
        Caller c = access.require(Action.EXPORT);
        if (body == null || StorageRules.blank(body.report())) throw new FieldValidationException("report", "Say which report.");
        if (body.rows() != null && (body.rows() < 0 || body.rows() > MAX_EXPORT_ROWS)) {
            throw new FieldValidationException("rows", "Export at most " + MAX_EXPORT_ROWS + " rows at a time.");
        }
        if (!StorageRules.blank(body.facilityId())) StorageAccess.requireFacility(c, body.facilityId());
        core.audit(c, "EXPORT", body.report(), "rows=" + body.rows() + " from=" + body.from() + " to=" + body.to(), body.facilityId());
        return Map.of("allowed", true);
    }

    public StorageBookingService.Page<StorageAudit> audit(Long from, Long to, String actor, String action, Integer page) {
        Caller c = access.require(Action.AUDIT);
        Criteria cr = Criteria.where("companyId").is(c.companyId());
        if (!c.everyFacility()) cr = cr.orOperator(Criteria.where("facilityId").in(c.facilityIds()), Criteria.where("facilityId").is(null));
        if (from != null || to != null) cr = cr.and("at").gte(from == null ? 0 : from).lte(to == null ? Long.MAX_VALUE : to);
        if (!StorageRules.blank(actor)) cr = cr.and("actorName").regex(Pattern.quote(actor.trim()), "i");
        if (!StorageRules.blank(action)) cr = cr.and("action").is(action.trim().toUpperCase());
        Query q = new Query(cr).with(Sort.by(Sort.Direction.DESC, "at"));
        long total = core.mongo().count(q, StorageAudit.class);
        int p = page == null || page < 1 ? 1 : page;
        return new StorageBookingService.Page<>(core.mongo().find(q.skip((long) (p - 1) * AUDIT_PAGE).limit(AUDIT_PAGE), StorageAudit.class), total);
    }

    /** Sign-ins to the hub are recorded when the menu is built (GET /me runs once per sign-in). */
    public void auditSignIn() {
        Caller c = access.caller();
        core.audit(c, "SIGN_IN", c.name(), "Opened the Storage Hub", null);
    }
}
