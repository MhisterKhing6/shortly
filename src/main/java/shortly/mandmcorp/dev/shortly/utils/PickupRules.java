package shortly.mandmcorp.dev.shortly.utils;

import shortly.mandmcorp.dev.shortly.enums.ParcelTypes;
import shortly.mandmcorp.dev.shortly.model.Parcel;

/**
 * Pickup requests (PICKUP_REQUESTS_BACKEND): the rider collects the parcel from the sender first, then delivers it.
 * On a PICKUP parcel {@code pickedUp} means "collected from the sender by the rider" and the parcel is still on its
 * way; on every other parcel it means "the customer collected it at the counter", which finishes the parcel.
 * Route plans give the collection point its own stop, {@code pickup:<parcelId>}, before the delivery stop.
 */
public final class PickupRules {

    public static final String STOP_PREFIX = "pickup:";

    private PickupRules() {}

    public static boolean isPickupRequest(Parcel p) {
        return p != null && p.getTypeofParcel() == ParcelTypes.PICKUP;
    }

    /** Collected by the customer at the counter: finished. A pickup request collected by the rider is not. */
    public static boolean collectedAtCounter(Parcel p) {
        return p != null && p.isPickedUp() && !isPickupRequest(p);
    }

    public static boolean isPickupStop(String stop) {
        return stop != null && stop.startsWith(STOP_PREFIX) && stop.length() > STOP_PREFIX.length();
    }

    public static String pickupStop(String parcelId) {
        return STOP_PREFIX + parcelId;
    }

    /** The parcel a route-plan stop belongs to: the id itself, or the id after {@code pickup:}. */
    public static String parcelIdOfStop(String stop) {
        return isPickupStop(stop) ? stop.substring(STOP_PREFIX.length()) : stop;
    }
}
