package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCount;
import shortly.mandmcorp.dev.shortly.model.storage.StorageIncident;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;

/**
 * Readable labels on records that store ids: printed refs on exceptions and approvals, location paths and item
 * details on stock counts. New exceptions and approvals store their refs; older ones get them filled when read.
 */
@Component
public class StorageLabels {

    private final StorageCore core;
    private final MongoTemplate mongo;

    public StorageLabels(StorageCore core) {
        this.core = core;
        this.mongo = core.mongo();
    }

    // ---------------- Exceptions and approvals ----------------

    public <T extends Collection<StorageIncident>> T incidents(T list) {
        if (list == null || list.isEmpty()) return list;
        Set<String> itemIds = new HashSet<>();
        Set<String> bookingIds = new HashSet<>();
        for (StorageIncident i : list) {
            if (i.getItemRefs() == null && i.getItemIds() != null) itemIds.addAll(i.getItemIds());
            if (i.getBookingRef() == null && i.getBookingId() != null) bookingIds.add(i.getBookingId());
        }
        Map<String, StorageItem> items = items(itemIds);
        Map<String, String> bookings = bookingRefs(bookingIds);
        for (StorageIncident i : list) {
            if (i.getItemRefs() == null) i.setItemRefs(refs(i.getItemIds(), items));
            if (i.getBookingRef() == null && i.getBookingId() != null) i.setBookingRef(bookings.get(i.getBookingId()));
        }
        return list;
    }

    public StorageIncident incident(StorageIncident i) {
        if (i != null) incidents(List.of(i));
        return i;
    }

    public <T extends Collection<StorageOverride>> T overrides(T list) {
        if (list == null || list.isEmpty()) return list;
        Map<String, String> bookings = bookingRefs(list.stream().filter(o -> o.getBookingRef() == null && o.getBookingId() != null)
                .map(StorageOverride::getBookingId).collect(Collectors.toSet()));
        for (StorageOverride o : list) if (o.getBookingRef() == null && o.getBookingId() != null) o.setBookingRef(bookings.get(o.getBookingId()));
        return list;
    }

    public StorageOverride override(StorageOverride o) {
        if (o != null) overrides(List.of(o));
        return o;
    }

    public static List<String> refs(List<String> itemIds, Map<String, StorageItem> items) {
        if (itemIds == null) return new ArrayList<>();
        return itemIds.stream().map(id -> { StorageItem it = items.get(id); return it == null ? null : it.getRef(); }).toList();
    }

    // ---------------- Stock counts ----------------

    public <T extends Collection<StorageCount>> T counts(T list) {
        if (list != null) list.forEach(this::count);
        return list;
    }

    /** Location names for the count, and paths, category, description and status on its lines. */
    public StorageCount count(StorageCount cnt) {
        if (cnt == null) return null;
        List<StorageCount.Line> lines = new ArrayList<>();
        lines.addAll(cnt.getExpectedItems());
        lines.addAll(cnt.getScans());
        StorageCount.Report r = cnt.getReport();
        if (r != null) {
            lines.addAll(r.getMatched());
            lines.addAll(r.getMissing());
            lines.addAll(r.getMisplaced());
            lines.addAll(r.getUnexpected());
        }
        Map<String, StorageItem> items = items(lines.stream().map(StorageCount.Line::getItemId).filter(Objects::nonNull).collect(Collectors.toSet()));
        // Unexpected items may be recorded in another facility: load those locations too.
        Set<String> facilities = new HashSet<>();
        facilities.add(cnt.getFacilityId());
        items.values().forEach(i -> { if (i.getFacilityId() != null) facilities.add(i.getFacilityId()); });
        Map<String, StorageLocation> locs = core.locationsOf(new ArrayList<>(facilities));

        cnt.setLocationNames(cnt.getLocationIds().stream().map(id -> pathOr(locs, id)).toList());
        for (StorageCount.Line l : lines) {
            StorageItem it = items.get(l.getItemId());
            if (it != null) {
                l.setCategory(it.getCategory());
                l.setDescription(it.getDescription());
            }
            String recorded = StorageCore.path(locs, l.getLocationId());
            l.setLocationPath(recorded);
            l.setRecordedPath(recorded);
            l.setFoundPath(StorageCore.path(locs, l.getFoundLocationId()));
        }
        // Reports finished before status was stored: show the item's status now.
        if (r != null) for (StorageCount.Line l : reportLines(r)) {
            StorageItem it = items.get(l.getItemId());
            if (l.getStatus() == null && it != null && it.getStatus() != null) l.setStatus(it.getStatus().name());
        }
        return cnt;
    }

    /** Stores the item status on each report line when the count finishes. */
    public void stampStatus(StorageCount.Report r) {
        List<StorageCount.Line> lines = reportLines(r);
        Map<String, StorageItem> items = items(lines.stream().map(StorageCount.Line::getItemId).filter(Objects::nonNull).collect(Collectors.toSet()));
        for (StorageCount.Line l : lines) {
            StorageItem it = items.get(l.getItemId());
            if (it != null && it.getStatus() != null) l.setStatus(it.getStatus().name());
        }
    }

    private static List<StorageCount.Line> reportLines(StorageCount.Report r) {
        List<StorageCount.Line> lines = new ArrayList<>();
        lines.addAll(r.getMatched());
        lines.addAll(r.getMissing());
        lines.addAll(r.getMisplaced());
        lines.addAll(r.getUnexpected());
        return lines;
    }

    private static String pathOr(Map<String, StorageLocation> locs, String id) {
        String p = StorageCore.path(locs, id);
        return p == null ? id : p;
    }

    // ---------------- Lookups ----------------

    private Map<String, StorageItem> items(Collection<String> ids) {
        if (ids.isEmpty()) return Map.of();
        return mongo.find(new Query(Criteria.where("_id").in(ids)), StorageItem.class).stream()
                .collect(Collectors.toMap(StorageItem::getId, Function.identity(), (a, b) -> a));
    }

    private Map<String, String> bookingRefs(Collection<String> ids) {
        if (ids.isEmpty()) return Map.of();
        Query q = new Query(Criteria.where("_id").in(ids));
        q.fields().include("ref");
        return mongo.find(q, StorageBooking.class).stream()
                .collect(Collectors.toMap(StorageBooking::getId, b -> b.getRef() == null ? "" : b.getRef(), (a, b) -> a));
    }
}
