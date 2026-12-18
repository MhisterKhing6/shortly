package shortly.mandmcorp.dev.shortly.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.enums.ParcelTypes;
import shortly.mandmcorp.dev.shortly.model.Parcel;

class PickupRulesTest {

    private static Parcel parcel(ParcelTypes type, boolean pickedUp) {
        Parcel p = new Parcel();
        p.setTypeofParcel(type);
        p.setPickedUp(pickedUp);
        return p;
    }

    @Test
    void collectedPickupRequestIsStillOnItsWay() {
        assertFalse(PickupRules.collectedAtCounter(parcel(ParcelTypes.PICKUP, true)));
        assertTrue(PickupRules.isPickupRequest(parcel(ParcelTypes.PICKUP, true)));
    }

    @Test
    void counterCollectionFinishesOtherParcels() {
        assertTrue(PickupRules.collectedAtCounter(parcel(ParcelTypes.PARCEL, true)));
        assertFalse(PickupRules.collectedAtCounter(parcel(ParcelTypes.PARCEL, false)));
    }

    @Test
    void pickupStopsBelongToTheirParcel() {
        assertEquals("pickup:P1", PickupRules.pickupStop("P1"));
        assertEquals("P1", PickupRules.parcelIdOfStop("pickup:P1"));
        assertEquals("P1", PickupRules.parcelIdOfStop("P1"));
        assertTrue(PickupRules.isPickupStop("pickup:P1"));
        assertFalse(PickupRules.isPickupStop("pickup:"));
        assertEquals("pickup:", PickupRules.parcelIdOfStop("pickup:"));
    }
}
