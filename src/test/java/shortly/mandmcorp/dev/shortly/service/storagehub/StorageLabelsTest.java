package shortly.mandmcorp.dev.shortly.service.storagehub;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCount;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageIncident;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StorageOverride;

class StorageLabelsTest {

    final MongoTemplate mongo = mock(MongoTemplate.class);
    final StorageCore core = mock(StorageCore.class);
    final StorageLabels labels;

    StorageLabelsTest() {
        when(core.mongo()).thenReturn(mongo);
        labels = new StorageLabels(core);
        StorageItem a = StorageItem.builder().id("i1").ref("SH-0001-1").facilityId("f1").category("BOX").description("Blue box")
                .status(ItemStatus.IN_STORAGE).locationId("s1").build();
        StorageItem b = StorageItem.builder().id("i2").ref("SH-0001-2").facilityId("f1").category("BAG").description("Black bag")
                .status(ItemStatus.RELEASED).locationId("s2").build();
        when(mongo.find(any(Query.class), eq(StorageItem.class))).thenReturn(List.of(a, b));
        when(mongo.find(any(Query.class), eq(StorageBooking.class))).thenReturn(List.of(StorageBooking.builder().id("b1").ref("SH-0001").build()));
        Map<String, StorageLocation> locs = Map.of(
                "z", StorageLocation.builder().id("z").name("Zone A").build(),
                "s1", StorageLocation.builder().id("s1").name("Shelf 1").parentId("z").build(),
                "s2", StorageLocation.builder().id("s2").name("Shelf 2").parentId("z").build());
        when(core.locationsOf(anyList())).thenReturn(locs);
    }

    @Test
    void incidentsAndOverridesGetPrintedRefs() {
        StorageIncident old = StorageIncident.builder().id("x").itemIds(List.of("i2", "i1")).bookingId("b1").build();
        StorageIncident stored = StorageIncident.builder().id("y").itemIds(List.of("i1")).itemRefs(List.of("kept")).bookingId("b1").bookingRef("kept").build();
        labels.incidents(List.of(old, stored));
        assertEquals(List.of("SH-0001-2", "SH-0001-1"), old.getItemRefs());
        assertEquals("SH-0001", old.getBookingRef());
        assertEquals(List.of("kept"), stored.getItemRefs());
        StorageOverride o = StorageOverride.builder().id("o").bookingId("b1").build();
        assertEquals("SH-0001", labels.override(o).getBookingRef());
    }

    @Test
    void countLinesGetPathsDetailsAndStatus() {
        StorageCount.Line missing = StorageCount.Line.builder().itemId("i1").ref("SH-0001-1").locationId("s1").build();
        StorageCount.Line unexpected = StorageCount.Line.builder().itemId("i2").ref("SH-0001-2").locationId("s2").foundLocationId("s1").build();
        StorageCount.Report r = new StorageCount.Report();
        r.getMissing().add(missing);
        r.getUnexpected().add(unexpected);
        StorageCount cnt = StorageCount.builder().facilityId("f1").locationIds(new ArrayList<>(List.of("s1", "gone"))).report(r).build();

        labels.count(cnt);

        assertEquals(List.of("Zone A › Shelf 1", "gone"), cnt.getLocationNames());
        assertEquals("Zone A › Shelf 1", missing.getLocationPath());
        assertEquals("BOX", missing.getCategory());
        assertEquals("Blue box", missing.getDescription());
        assertEquals("Zone A › Shelf 2", unexpected.getRecordedPath());
        assertEquals("Zone A › Shelf 1", unexpected.getFoundPath());
        assertEquals("RELEASED", unexpected.getStatus());
    }

    @Test
    void finishStampsTheStatusAtThatMoment() {
        StorageCount.Report r = new StorageCount.Report();
        StorageCount.Line l = StorageCount.Line.builder().itemId("i2").build();
        r.getUnexpected().add(l);
        labels.stampStatus(r);
        assertEquals("RELEASED", l.getStatus());
    }
}
