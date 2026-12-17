package shortly.mandmcorp.dev.shortly.service.storagehub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.storage.StorageCount;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.DueState;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.FeeMode;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.LocationKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.ItemCheck;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.ScanKind;

class StorageRulesTest {

    private static final ZoneId ACCRA = ZoneId.of("Africa/Accra");

    private static long at(int y, int m, int d) {
        return LocalDate.of(y, m, d).atTime(12, 0).atZone(ACCRA).toInstant().toEpochMilli();
    }

    @Test
    void rolesAndActions() {
        assertTrue(StorageRules.can(List.of(StorageRole.ADMIN), Action.STAFF));
        assertTrue(StorageRules.can(List.of(StorageRole.INTAKE), Action.BOOK));
        assertFalse(StorageRules.can(List.of(StorageRole.INTAKE), Action.RELEASE));
        assertFalse(StorageRules.can(List.of(StorageRole.AUDITOR), Action.MOVE));
        assertTrue(StorageRules.can(List.of(StorageRole.AUDITOR), Action.EXPORT));
        assertFalse(StorageRules.can(List.of(), Action.VIEW));
        assertFalse(StorageRules.can(List.of(StorageRole.SUPERVISOR), Action.SETUP));
        assertEquals("Your storage role can't release items.", StorageRules.refusal(Action.RELEASE));
    }

    @Test
    void bookingStatusFollowsItems() {
        assertEquals(BookingStatus.CANCELLED, StorageRules.bookingStatusOf(true, List.of(ItemStatus.EXPECTED)));
        assertEquals(BookingStatus.ACTIVE, StorageRules.bookingStatusOf(false, List.of(ItemStatus.IN_STORAGE, ItemStatus.RECEIVED)));
        assertEquals(BookingStatus.PART_RELEASED, StorageRules.bookingStatusOf(false, List.of(ItemStatus.RELEASED, ItemStatus.IN_STORAGE)));
        assertEquals(BookingStatus.CLOSED, StorageRules.bookingStatusOf(false, List.of(ItemStatus.RELEASED, ItemStatus.DECLINED)));
    }

    @Test
    void manualTransitions() {
        assertTrue(StorageRules.manualTransitionAllowed(ItemStatus.IN_STORAGE, ItemStatus.ON_HOLD));
        assertFalse(StorageRules.manualTransitionAllowed(ItemStatus.IN_STORAGE, ItemStatus.RELEASED));
        assertFalse(StorageRules.manualTransitionAllowed(ItemStatus.RELEASED, ItemStatus.IN_STORAGE));
        assertTrue(StorageRules.statusChangeNeedsSupervisor(ItemStatus.ON_HOLD, ItemStatus.IN_STORAGE));
        assertFalse(StorageRules.statusChangeNeedsSupervisor(ItemStatus.IN_STORAGE, ItemStatus.ON_HOLD));
    }

    @Test
    void fees() {
        StoragePolicy flat = StorageRules.defaultPolicy().toBuilder().feeMode(FeeMode.FLAT_PER_ITEM).flatFee(50).build();
        assertEquals(100.0, StorageRules.baseFeeOf(flat, List.of("SMALL", "LARGE")));
        StoragePolicy sized = StorageRules.defaultPolicy().toBuilder().feeMode(FeeMode.BY_SIZE).build();
        assertEquals(StorageRules.sizeFee(sized, "SMALL") + StorageRules.sizeFee(sized, "LARGE"),
                StorageRules.baseFeeOf(sized, List.of("small", "LARGE")));

        StoragePolicy late = StorageRules.defaultPolicy().toBuilder().lateFeePerDay(5).graceDays(3).build();
        long due = at(2026, 3, 1);
        // 10 days past due, 3 of grace: 7 days for the held item; the other left 2 days after due: nothing.
        List<Long> ends = new ArrayList<>(Arrays.asList(null, at(2026, 3, 3)));
        assertEquals(35.0, StorageRules.lateFeeOf(late, due, ends, at(2026, 3, 11), ACCRA));
        assertEquals(0.0, StorageRules.lateFeeOf(late, null, ends, at(2026, 3, 11), ACCRA));
    }

    @Test
    void dueStates() {
        StoragePolicy p = StorageRules.defaultPolicy().toBuilder().reminderDaysBefore(3).abandonedAfterDays(30).build();
        long due = at(2026, 6, 10);
        assertEquals(DueState.OK, StorageRules.dueStateOf(due, at(2026, 6, 1), p, ACCRA));
        assertEquals(DueState.SOON, StorageRules.dueStateOf(due, at(2026, 6, 8), p, ACCRA));
        assertEquals(DueState.DUE_TODAY, StorageRules.dueStateOf(due, at(2026, 6, 10), p, ACCRA));
        assertEquals(DueState.OVERDUE, StorageRules.dueStateOf(due, at(2026, 6, 11), p, ACCRA));
        assertEquals(DueState.ABANDONED, StorageRules.dueStateOf(due, at(2026, 7, 20), p, ACCRA));
    }

    @Test
    void masking() {
        assertEquals("+233•••••4567", StorageRules.maskPhone("+233201234567"));
        assertEquals("•••567", StorageRules.maskStudentId("UG1234567"));
        assertEquals("Akua T.", StorageRules.shortName("Akua  Mensah Tetteh"));
        assertEquals("Akua", StorageRules.firstName("Akua Tetteh"));
    }

    @Test
    void scansAndRefs() {
        assertEquals(ScanKind.ITEM_TOKEN, StorageRules.parseScan("https://app.example/storage/scan?c=sq_abc123").kind());
        assertEquals("sq_abc123", StorageRules.parseScan("https://app.example/storage/scan?c=sq_abc123").value());
        assertEquals(ScanKind.LOCATION_TOKEN, StorageRules.parseScan("sl_zz").kind());
        String itemRef = StorageRules.itemRef("acc", 1, 42, 3);
        assertEquals("SH-ACC01-000042-03", itemRef);
        assertEquals(ScanKind.ITEM_REF, StorageRules.parseScan(itemRef.toLowerCase()).kind());
        assertEquals("SH-2026-00042", StorageRules.bookingRef(2026, 42));
        assertEquals(ScanKind.BOOKING_REF, StorageRules.parseScan("SH-2026-00042").kind());
        assertEquals(ScanKind.TEXT, StorageRules.parseScan("Akua").kind());
        assertEquals("EX-0007", StorageRules.incidentRef(7));
    }

    @Test
    void moves() {
        assertNull(StorageRules.moveProblem(ItemStatus.IN_STORAGE, "f1", "a", "f1", "b", LocationKind.SHELF, true, 10, 3));
        assertEquals("That location is full.", StorageRules.moveProblem(ItemStatus.IN_STORAGE, "f1", "a", "f1", "b", LocationKind.SHELF, true, 3, 3));
        assertNotNull(StorageRules.moveProblem(ItemStatus.IN_STORAGE, "f1", "a", "f2", "b", LocationKind.SHELF, true, null, 0));
        assertNotNull(StorageRules.moveProblem(ItemStatus.IN_STORAGE, "f1", "a", "f1", "b", LocationKind.ZONE, true, null, 0));
        assertNotNull(StorageRules.moveProblem(ItemStatus.MISSING, "f1", "a", "f1", "b", LocationKind.SHELF, true, null, 0));
        assertNotNull(StorageRules.moveProblem(ItemStatus.RELEASED, "f1", "a", "f1", "b", LocationKind.SHELF, true, null, 0));
    }

    @Test
    void authorisations() {
        long now = at(2026, 1, 1);
        assertTrue(StorageRules.authorisationProblems("Kofi Mensah", "+233201234567", "AB12", now, now + 10 * StorageRules.DAY_MS, now).isEmpty());
        assertTrue(StorageRules.authorisationProblems("Kofi Mensah", "+233201234567", "AB12", now, now + 61 * StorageRules.DAY_MS, now)
                .containsKey("validUntil"));
        assertTrue(StorageRules.authorisationProblems("K", "0201", "A", now, now, now).keySet()
                .containsAll(List.of("name", "phone", "idLast4", "validUntil")));
    }

    @Test
    void releaseBlocksAndChecks() {
        assertNull(StorageRules.itemReleaseBlock(ItemStatus.READY_FOR_COLLECTION, false, false, true, false));
        assertEquals("On hold.", StorageRules.itemReleaseBlock(ItemStatus.ON_HOLD, false, false, false, false));
        assertNull(StorageRules.itemReleaseBlock(ItemStatus.ON_HOLD, true, false, false, false));
        assertEquals("Already released.", StorageRules.itemReleaseBlock(ItemStatus.RELEASED, true, false, false, false));
        assertNotNull(StorageRules.itemReleaseBlock(ItemStatus.IN_STORAGE, false, true, true, false));
        assertNull(StorageRules.itemReleaseBlock(ItemStatus.IN_STORAGE, false, true, true, true));

        StoragePolicy p = StorageRules.defaultPolicy();
        Map<String, String> ok = StorageRules.releaseProblems(p, false, null, true, true, false, List.of("i1"), Map.of("i1", false),
                List.of(new ItemCheck("i1", true, true, null)), "akua tetteh", 1L, "Akua Tetteh");
        assertTrue(ok.isEmpty(), ok.toString());
        Map<String, String> bad = StorageRules.releaseProblems(p, false, null, false, false, false, List.of("i1"), Map.of("i1", true),
                List.of(new ItemCheck("i1", true, true, false)), "Someone", null, "Akua Tetteh");
        assertTrue(bad.keySet().containsAll(List.of("idChecked", "payment", "checks.0", "acknowledgement.typedName", "acknowledgement.acceptedAt")), bad.toString());
    }

    @Test
    void countReport() {
        List<StorageCount.Line> expected = List.of(
                StorageCount.Line.builder().itemId("a").locationId("s1").build(),
                StorageCount.Line.builder().itemId("b").locationId("s1").build(),
                StorageCount.Line.builder().itemId("c").locationId("s1").build());
        List<StorageCount.Line> scans = List.of(
                StorageCount.Line.builder().itemId("a").foundLocationId("s1").build(),
                StorageCount.Line.builder().itemId("b").foundLocationId("s2").build(),
                StorageCount.Line.builder().itemId("x").foundLocationId("s1").build());
        StorageCount.Report r = StorageRules.countDiscrepancies(expected, scans);
        assertEquals(1, r.getMatched().size());
        assertEquals("b", r.getMisplaced().get(0).getItemId());
        assertEquals("c", r.getMissing().get(0).getItemId());
        assertEquals("x", r.getUnexpected().get(0).getItemId());
    }

    @Test
    void policyAndTerms() {
        assertTrue(StorageRules.policyProblems(StorageRules.defaultPolicy()).isEmpty());
        assertEquals("v2", StorageRules.nextTermsVersion("v1"));
        assertEquals("v1", StorageRules.nextTermsVersion(null));
        assertNull(StorageRules.overrideReasonProblem("Customer lost the phone with the code"));
        assertNotNull(StorageRules.overrideReasonProblem("too short"));
    }
}
