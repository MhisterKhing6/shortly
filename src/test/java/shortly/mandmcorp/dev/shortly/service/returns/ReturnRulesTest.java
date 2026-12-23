package shortly.mandmcorp.dev.shortly.service.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.enums.ParcelTypes;
import shortly.mandmcorp.dev.shortly.model.CounterPayment;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.returns.ParcelReturn;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.CandidateWhy;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnAction;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnRoute;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnStatus;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnToSender;

class ReturnRulesTest {

    private static Parcel parcel() {
        Parcel p = new Parcel();
        p.setParcelId("PF1");
        return p;
    }

    // ---- section 5: when a return can't start

    @Test
    void blockers() {
        Parcel p = parcel();
        assertNull(ReturnRules.startBlocker(p));

        p.setReturnToSender(new ReturnToSender("r1", ReturnStatus.ON_THE_WAY));
        assertEquals("This parcel is already going back to the sender.", ReturnRules.startBlocker(p));
        p.setReturnToSender(new ReturnToSender("r1", ReturnStatus.CANCELLED));
        assertNull(ReturnRules.startBlocker(p), "a cancelled return doesn't block a new one");

        p = parcel();
        p.setDelivered(true);
        assertEquals("This parcel was already delivered.", ReturnRules.startBlocker(p));

        p = parcel();
        p.setCounterPayment(new CounterPayment());
        assertEquals("This parcel was already collected.", ReturnRules.startBlocker(p));

        p = parcel();
        p.setActiveAssignmentId("A1");
        assertEquals("This parcel is with a rider. Take it off the rider first.", ReturnRules.startBlocker(p));
    }

    @Test
    void riderCollectedPickupRequestCanStillGoBack() {
        Parcel p = parcel();
        p.setTypeofParcel(ParcelTypes.PICKUP);
        p.setPickedUp(true);
        assertNull(ReturnRules.startBlocker(p));
        p.setTypeofParcel(ParcelTypes.PARCEL);
        assertEquals("This parcel was already collected.", ReturnRules.startBlocker(p));
    }

    @Test
    void refusedWinsOverNotDelivered() {
        Parcel p = parcel();
        assertNull(ReturnRules.why(p));
        p.setReturnCount(1); // legacy parcel without the flag
        assertEquals(CandidateWhy.NOT_DELIVERED, ReturnRules.why(p));
        p.setReturned(false); // "Deliver again" cleared it
        assertNull(ReturnRules.why(p));
        p.setReturned(true);
        p.setRefusedAt(1L);
        assertEquals(CandidateWhy.REFUSED, ReturnRules.why(p));
    }

    // ---- section 3: steps

    @Test
    void stepTable() {
        assertEquals(ReturnStatus.WAITING_TO_LEAVE, ReturnRules.initialStatus(ReturnRoute.STATION));
        assertEquals(ReturnStatus.WAITING_TO_LEAVE, ReturnRules.initialStatus(ReturnRoute.DRIVER));
        assertEquals(ReturnStatus.READY_FOR_SENDER, ReturnRules.initialStatus(ReturnRoute.COLLECT_HERE));

        assertEquals(ReturnStatus.ON_THE_WAY, ReturnRules.next(ReturnStatus.WAITING_TO_LEAVE, ReturnRoute.STATION, ReturnAction.SEND));
        assertEquals(ReturnStatus.READY_FOR_SENDER, ReturnRules.next(ReturnStatus.ON_THE_WAY, ReturnRoute.STATION, ReturnAction.ARRIVE));
        assertNull(ReturnRules.next(ReturnStatus.ON_THE_WAY, ReturnRoute.DRIVER, ReturnAction.ARRIVE));
        assertEquals(ReturnStatus.HANDED_OVER, ReturnRules.next(ReturnStatus.READY_FOR_SENDER, ReturnRoute.STATION, ReturnAction.HAND_OVER));
        assertEquals(ReturnStatus.HANDED_OVER, ReturnRules.next(ReturnStatus.ON_THE_WAY, ReturnRoute.DRIVER, ReturnAction.HAND_OVER));
        assertNull(ReturnRules.next(ReturnStatus.ON_THE_WAY, ReturnRoute.STATION, ReturnAction.HAND_OVER));
        assertEquals(ReturnStatus.HANDED_OVER, ReturnRules.next(ReturnStatus.READY_FOR_SENDER, ReturnRoute.COLLECT_HERE, ReturnAction.HAND_OVER));

        assertEquals(ReturnStatus.CANCELLED, ReturnRules.next(ReturnStatus.WAITING_TO_LEAVE, ReturnRoute.STATION, ReturnAction.CANCEL));
        assertEquals(ReturnStatus.CANCELLED, ReturnRules.next(ReturnStatus.READY_FOR_SENDER, ReturnRoute.COLLECT_HERE, ReturnAction.CANCEL));
        assertNull(ReturnRules.next(ReturnStatus.ON_THE_WAY, ReturnRoute.STATION, ReturnAction.CANCEL), "can't cancel once it left");
        assertNull(ReturnRules.next(ReturnStatus.READY_FOR_SENDER, ReturnRoute.STATION, ReturnAction.CANCEL));
        assertNull(ReturnRules.next(ReturnStatus.HANDED_OVER, ReturnRoute.STATION, ReturnAction.HAND_OVER), "two clicks: the second is refused");
    }

    @Test
    void onlyTheStationHoldingTheParcelRecordsAStep() {
        ParcelReturn r = ParcelReturn.builder().route(ReturnRoute.STATION).status(ReturnStatus.WAITING_TO_LEAVE)
                .fromOfficeId("A").toOfficeId("B").build();
        assertTrue(ReturnRules.canDo(r, ReturnAction.SEND, "A"));
        assertFalse(ReturnRules.canDo(r, ReturnAction.SEND, "B"));
        r.setStatus(ReturnStatus.ON_THE_WAY);
        assertTrue(ReturnRules.canDo(r, ReturnAction.ARRIVE, "B"));
        assertFalse(ReturnRules.canDo(r, ReturnAction.ARRIVE, "A"), "the sending station can't confirm arrival");
        r.setStatus(ReturnStatus.READY_FOR_SENDER);
        assertTrue(ReturnRules.canDo(r, ReturnAction.HAND_OVER, "B"));
        assertFalse(ReturnRules.canDo(r, ReturnAction.HAND_OVER, "A"));

        ParcelReturn d = ParcelReturn.builder().route(ReturnRoute.DRIVER).status(ReturnStatus.ON_THE_WAY).fromOfficeId("A").build();
        assertTrue(ReturnRules.canDo(d, ReturnAction.HAND_OVER, "A"));
    }

    // ---- section 4: forms

    @Test
    void startProblems() {
        Map<String, String> p = ReturnRules.startProblems(
                new ReturnRules.StartInput("PF1", "Other", " ", "STATION", "A", "", "024", -1.0), "A");
        assertTrue(p.containsKey("note"));
        assertTrue(p.containsKey("toOfficeId"), "not the caller's own station");
        assertTrue(p.containsKey("senderName"));
        assertTrue(p.containsKey("senderPhoneNumber"));
        assertTrue(p.containsKey("returnFee"));

        assertTrue(ReturnRules.startProblems(new ReturnRules.StartInput("PF1", "Recipient refused", null, "COLLECT_HERE",
                null, "Ama", "0241234567", null), "A").isEmpty());
        assertTrue(ReturnRules.startProblems(new ReturnRules.StartInput("PF1", "x", null, "BOAT", null, "Ama", "0241234567", null), "A")
                .containsKey("route"));
    }

    @Test
    void feeHasAtMostTwoDecimals() {
        assertNull(ReturnRules.feeProblem(null));
        assertNull(ReturnRules.feeProblem(0.0));
        assertNull(ReturnRules.feeProblem(20.5));
        assertNull(ReturnRules.feeProblem(19.99));
        assertEquals("Use at most two decimals.", ReturnRules.feeProblem(1.234));
        assertEquals("Enter 0 or more.", ReturnRules.feeProblem(-0.01));
    }

    @Test
    void sendNeedsDriverAndVehicle() {
        assertEquals(3, ReturnRules.sendProblems(null, "", " ").size());
        assertTrue(ReturnRules.sendProblems("Kofi", "0241234567", "GR 1234-20").isEmpty());
    }

    // ---- section 8: the text

    @Test
    void readyText() {
        assertEquals("Hello Ama, your parcel PF1 has come back because the delivery failed. Collect it at Accra Central. Nothing to pay.",
                ReturnRules.readyText("Ama", "PF1", "Accra Central", "Recipient refused", 0));
        assertEquals("Hello Ama, your parcel PF1 has come back as you asked. Collect it at Kumasi. Fee to pay: GHS 20.00.",
                ReturnRules.readyText("Ama", "PF1", "Kumasi", "Sender asked for it back", 20));
        String withNote = ReturnRules.readyText("Ama", "PF1", "Kumasi", "Other", 0);
        assertFalse(withNote.contains("Other"), "never the reason");
        assertFalse(ReturnRules.textsSender(ReturnRoute.DRIVER));
        assertTrue(ReturnRules.textsSender(ReturnRoute.COLLECT_HERE));
    }
}
