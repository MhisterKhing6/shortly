package shortly.mandmcorp.dev.shortly.service.fleet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectCategory;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Disposition;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.InspectionStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.ItemResult;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;

class FleetRulesTest {

    private static final long NOW = 1_800_000_000_000L;

    private static List<Inspection.Item> allOk() {
        List<Inspection.Item> items = new ArrayList<>();
        for (String k : FleetRules.ALL_ITEMS) items.add(new Inspection.Item(k, ItemResult.OK, null, null));
        return items;
    }

    private static void set(List<Inspection.Item> items, String key, ItemResult r, String note, String photo) {
        items.removeIf(i -> i.getKey().equals(key));
        items.add(new Inspection.Item(key, r, note, photo));
    }

    private static Inspection.Readiness ready() {
        return new Inspection.Readiness(true, true, true, true, true, null);
    }

    @Test
    void checklistHas32Items() {
        assertEquals(32, FleetRules.ALL_ITEMS.size());
        assertEquals(10, FleetRules.CRITICAL_ITEMS.size());
    }

    @Test
    void validInspectionHasNoErrors() {
        assertTrue(FleetRules.validateInspection(allOk(), ready()).isEmpty());
    }

    @Test
    void missingItemNaOnWrongItemAndMissingNotesAreRejected() {
        List<Inspection.Item> items = allOk();
        items.removeIf(i -> i.getKey().equals("horn"));
        assertTrue(FleetRules.validateInspection(items, ready()).containsKey("items"));

        items = allOk();
        set(items, "headlight", ItemResult.NA, null, null);
        assertTrue(FleetRules.validateInspection(items, ready()).containsKey("items.headlight"));

        items = allOk();
        set(items, "chain", ItemResult.NA, null, null);
        assertTrue(FleetRules.validateInspection(items, ready()).isEmpty());

        items = allOk();
        set(items, "oil", ItemResult.MONITOR, " ", null);
        assertTrue(FleetRules.validateInspection(items, ready()).containsKey("items.oil"));

        items = allOk();
        set(items, "brake_front", ItemResult.FAIL, "spongy", null);
        assertTrue(FleetRules.validateInspection(items, ready()).containsKey("items.brake_front"), "critical FAIL needs a photo");
        set(items, "brake_front", ItemResult.FAIL, "spongy", "https://x/p.jpg");
        assertTrue(FleetRules.validateInspection(items, ready()).isEmpty());
    }

    @Test
    void readinessChecksMustAllBeTrue() {
        Inspection.Readiness r = ready();
        r.setLoadOk(false);
        Map<String, String> errors = FleetRules.validateInspection(allOk(), r);
        assertTrue(errors.containsKey("readiness.load_ok"));
        assertTrue(FleetRules.validateInspection(allOk(), null).containsKey("readiness"));
    }

    @Test
    void dispositionIsComputed() {
        List<Inspection.Item> items = allOk();
        assertEquals(Disposition.PASS, FleetRules.disposition(items));
        set(items, "horn", ItemResult.MONITOR, "weak", null);
        assertEquals(Disposition.PASS_WITH_MONITORING, FleetRules.disposition(items));
        set(items, "horn", ItemResult.FAIL, "dead", null);
        assertEquals(Disposition.PASS_WITH_MONITORING, FleetRules.disposition(items));
        set(items, "tyre_rear", ItemResult.FAIL, "flat", "p");
        assertEquals(Disposition.DO_NOT_DISPATCH, FleetRules.disposition(items));
    }

    @Test
    void defectCategoryAndSeverityFromItem() {
        assertEquals(DefectCategory.BRAKES, FleetRules.categoryForItem("brake_rear"));
        assertEquals(DefectCategory.TYRES, FleetRules.categoryForItem("wheels"));
        assertEquals(DefectCategory.ELECTRICAL, FleetRules.categoryForItem("dashboard"));
        assertEquals(DefectCategory.ENGINE, FleetRules.categoryForItem("oil"));
        assertEquals(DefectCategory.DELIVERY_BOX, FleetRules.categoryForItem("carrier"));
        assertEquals(DefectCategory.OTHER, FleetRules.categoryForItem("vest"));
        assertEquals(Severity.CRITICAL, FleetRules.severityForItem("steering", ItemResult.FAIL));
        assertEquals(Severity.HIGH, FleetRules.severityForItem("horn", ItemResult.FAIL));
        assertEquals(Severity.LOW, FleetRules.severityForItem("steering", ItemResult.MONITOR));
    }

    @Test
    void removeFromServiceRule() {
        assertTrue(FleetRules.mustRemoveFromService(Severity.CRITICAL, DefectCategory.BODY));
        assertTrue(FleetRules.mustRemoveFromService(Severity.HIGH, DefectCategory.BRAKES));
        assertTrue(FleetRules.mustRemoveFromService(Severity.HIGH, DefectCategory.STRUCTURE));
        assertFalse(FleetRules.mustRemoveFromService(Severity.HIGH, DefectCategory.ELECTRICAL));
        assertFalse(FleetRules.mustRemoveFromService(Severity.MEDIUM, DefectCategory.BRAKES));
    }

    @Test
    void docsBlockingListsMissingAndExpired() {
        List<DocType> blocking = FleetRules.docsBlocking(
                Map.of(DocType.INSURANCE, NOW - 1, DocType.ROADWORTHY, NOW + FleetRules.DAY_MS),
                EnumSet.of(DocType.INSURANCE, DocType.ROADWORTHY), NOW);
        assertEquals(List.of(DocType.INSURANCE, DocType.REGISTRATION), blocking);
        assertEquals(FleetRules.DocState.EXPIRING, FleetRules.docState(true, NOW + 5 * FleetRules.DAY_MS, NOW, 30));
        assertEquals(FleetRules.DocState.VALID, FleetRules.docState(true, null, NOW, 30));
        assertEquals(FleetRules.DocState.MISSING, FleetRules.docState(false, null, NOW, 30));
    }

    @Test
    void afterHoursWindowRunsPastMidnight() {
        assertTrue(FleetRules.inWindow(LocalTime.of(21, 0), "20:00", "06:00"));
        assertTrue(FleetRules.inWindow(LocalTime.of(5, 59), "20:00", "06:00"));
        assertFalse(FleetRules.inWindow(LocalTime.of(6, 0), "20:00", "06:00"));
        assertFalse(FleetRules.inWindow(LocalTime.of(12, 0), "20:00", "06:00"));
        assertTrue(FleetRules.inWindow(LocalTime.of(13, 0), "12:00", "14:00"));
        assertFalse(FleetRules.inWindow(LocalTime.of(13, 0), "12:00", "12:00"));
        assertTrue(FleetRules.isHHmm("06:00"));
        assertFalse(FleetRules.isHHmm("6:00"));
        assertFalse(FleetRules.isHHmm("24:00"));
    }

    private static FleetRules.ReadinessInput input(VehicleStatus vs, InspectionStatus is, Disposition d, boolean out,
                                                   boolean licence, Long licenceExp, List<DocType> docs, boolean ignoreCheckout) {
        return new FleetRules.ReadinessInput("v1", vs, is, d, out, licence, licenceExp, docs, NOW, 30, ignoreCheckout);
    }

    @Test
    void readyOnlyWhenAllFiveHold() {
        FleetRules.Readiness r = FleetRules.evaluate(input(VehicleStatus.ACTIVE, InspectionStatus.VERIFIED, Disposition.PASS,
                true, true, NOW + 100 * FleetRules.DAY_MS, List.of(), false));
        assertTrue(r.ready());
        assertTrue(r.warnings().isEmpty());

        r = FleetRules.evaluate(input(VehicleStatus.RESTRICTED, InspectionStatus.VERIFIED, Disposition.PASS_WITH_MONITORING,
                true, true, NOW + 10 * FleetRules.DAY_MS, List.of(), false));
        assertTrue(r.ready());
        assertEquals(2, r.warnings().size(), "monitoring and licence expiring soon are warnings");

        r = FleetRules.evaluate(input(VehicleStatus.IN_REPAIR, InspectionStatus.SUBMITTED, Disposition.PASS,
                false, false, null, List.of(DocType.INSURANCE), false));
        assertFalse(r.ready());
        assertEquals(5, r.blockers().size());

        r = FleetRules.evaluate(input(VehicleStatus.ACTIVE, InspectionStatus.VERIFIED, Disposition.DO_NOT_DISPATCH,
                true, true, NOW - 1, List.of(), false));
        assertEquals(2, r.blockers().size());

        r = FleetRules.evaluate(input(VehicleStatus.ACTIVE, InspectionStatus.VERIFIED, Disposition.PASS,
                false, true, null, List.of(), true));
        assertTrue(r.ready(), "check-out ignored when creating the check-out");

        r = FleetRules.evaluate(new FleetRules.ReadinessInput(null, null, null, null, false, true, null, List.of(), NOW, 30, false));
        assertTrue(r.blockers().contains("no vehicle"));
    }
}
