package shortly.mandmcorp.dev.shortly.service.returns;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import shortly.mandmcorp.dev.shortly.enums.ParcelStatus;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.returns.ParcelReturn;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.CandidateWhy;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnAction;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnRoute;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnStatus;
import shortly.mandmcorp.dev.shortly.utils.PickupRules;

/**
 * Return-to-sender rules (RETURNS_BACKEND_SPEC 3, 5, 8, 9): the server side of the frontend's returnRules.ts
 * (startBlocker, returnActions, startProblems, sendProblems, readyText). Pure, so the app and the server agree;
 * change both together.
 */
public final class ReturnRules {

    private ReturnRules() {}

    public static final String REASON_OTHER = "Other";
    public static final String REASON_SENDER_ASKED = "Sender asked for it back";
    public static final String MOVED_ON = "This return has moved on. Refresh to see where it is.";

    // ------------------------------------------------------------------ the parcel

    /** The parcel is on a return that hasn't been cancelled (open or handed over). */
    public static boolean goingBack(Parcel p) {
        return p != null && p.getReturnToSender() != null && p.getReturnToSender().getStatus() != ReturnStatus.CANCELLED;
    }

    /** Mongo condition: the parcel isn't on a return (none, or the last one was cancelled). */
    public static org.springframework.data.mongodb.core.query.Criteria notGoingBackCriteria() {
        return new org.springframework.data.mongodb.core.query.Criteria().orOperator(
                org.springframework.data.mongodb.core.query.Criteria.where("returnToSender").is(null),
                org.springframework.data.mongodb.core.query.Criteria.where("returnToSender.status").is(ReturnStatus.CANCELLED.name()));
    }

    /** A rider brought the parcel back undelivered: it waits for "Deliver again" or a return to the sender. */
    public static void markFailedDelivery(Parcel p, String reason) {
        p.setReturned(true);
        p.setReturnedAt(System.currentTimeMillis());
        p.setReturnedReason(blank(reason) ? null : reason.trim());
    }

    /** 409 message for assigning or collecting a returning parcel (spec 6). */
    public static String goingBackMessage(String parcelId) {
        return parcelId + " is going back to the sender. Cancel the return first.";
    }

    public static boolean withRider(Parcel p) {
        return p.getActiveAssignmentId() != null || p.isParcelAssigned();
    }

    public static boolean collected(Parcel p) {
        return p.getCounterPayment() != null || PickupRules.collectedAtCounter(p);
    }

    /** Why a return can't start, or null (spec 5). A rider-collected pickup request isn't "collected". */
    public static String startBlocker(Parcel p) {
        if (goingBack(p)) return "This parcel is already going back to the sender.";
        if (p.isDelivered()) return "This parcel was already delivered.";
        if (collected(p)) return "This parcel was already collected.";
        if (withRider(p)) return "This parcel is with a rider. Take it off the rider first.";
        if (p.getParcelStatus() == ParcelStatus.REVERSED) return "This parcel was already returned to the sender.";
        return null;
    }

    /** A rider brought it back and nobody has decided yet. Parcels from before the flag: returnCount > 0. */
    public static boolean notDelivered(Parcel p) {
        return p.getReturned() != null ? p.getReturned() : p.getReturnCount() > 0;
    }

    public static boolean refused(Parcel p) {
        return p.getRefusedAt() != null;
    }

    /** REFUSED wins when both apply; null when the parcel isn't waiting for a decision. */
    public static CandidateWhy why(Parcel p) {
        if (refused(p)) return CandidateWhy.REFUSED;
        if (notDelivered(p)) return CandidateWhy.NOT_DELIVERED;
        return null;
    }

    // ------------------------------------------------------------------ steps

    public static ReturnStatus initialStatus(ReturnRoute route) {
        return route == ReturnRoute.COLLECT_HERE ? ReturnStatus.READY_FOR_SENDER : ReturnStatus.WAITING_TO_LEAVE;
    }

    /** Where a step takes the return, or null when the step isn't allowed from where it is now (spec 3). */
    public static ReturnStatus next(ReturnStatus status, ReturnRoute route, ReturnAction action) {
        if (status == null || route == null || action == null) return null;
        return switch (action) {
            case SEND -> status == ReturnStatus.WAITING_TO_LEAVE && route != ReturnRoute.COLLECT_HERE ? ReturnStatus.ON_THE_WAY : null;
            case ARRIVE -> status == ReturnStatus.ON_THE_WAY && route == ReturnRoute.STATION ? ReturnStatus.READY_FOR_SENDER : null;
            case HAND_OVER -> (status == ReturnStatus.READY_FOR_SENDER && route != ReturnRoute.DRIVER)
                    || (status == ReturnStatus.ON_THE_WAY && route == ReturnRoute.DRIVER) ? ReturnStatus.HANDED_OVER : null;
            case CANCEL -> status == ReturnStatus.WAITING_TO_LEAVE
                    || (status == ReturnStatus.READY_FOR_SENDER && route == ReturnRoute.COLLECT_HERE) ? ReturnStatus.CANCELLED : null;
            case START -> null;
        };
    }

    /** The station allowed to record a step: the receiving station for arrive and a STATION hand-over, else the starting one. */
    public static String stepOffice(ParcelReturn r, ReturnAction action) {
        boolean receiving = action == ReturnAction.ARRIVE || (action == ReturnAction.HAND_OVER && r.getRoute() == ReturnRoute.STATION);
        return receiving ? r.getToOfficeId() : r.getFromOfficeId();
    }

    /** True when this station may record the step now. Anything else is a 409 with MOVED_ON. */
    public static boolean canDo(ParcelReturn r, ReturnAction action, String officeId) {
        return next(r.getStatus(), r.getRoute(), action) != null && officeId != null && officeId.equals(stepOffice(r, action));
    }

    // ------------------------------------------------------------------ forms

    public record StartInput(String parcelId, String reason, String note, String route, String toOfficeId,
                             String senderName, String senderPhoneNumber, Double returnFee) {}

    /** Field problems of POST /returns (spec 4); empty when the form is fine. */
    public static Map<String, String> startProblems(StartInput in, String callerOfficeId) {
        Map<String, String> p = new LinkedHashMap<>();
        if (in == null) {
            p.put("parcelId", "Choose the parcel.");
            return p;
        }
        if (blank(in.parcelId())) p.put("parcelId", "Choose the parcel.");
        if (blank(in.reason())) p.put("reason", "Choose why it's going back.");
        else if (REASON_OTHER.equalsIgnoreCase(in.reason().trim()) && blank(in.note())) p.put("note", "Say why it's going back.");
        ReturnRoute route = route(in.route());
        if (route == null) p.put("route", "Choose how it goes back.");
        if (route == ReturnRoute.STATION) {
            if (blank(in.toOfficeId())) p.put("toOfficeId", "Choose the station it goes to.");
            else if (Objects.equals(in.toOfficeId(), callerOfficeId)) p.put("toOfficeId", "Choose another station, or let the sender collect it here.");
        }
        if (blank(in.senderName())) p.put("senderName", "Enter the sender's name.");
        if (blank(in.senderPhoneNumber())) p.put("senderPhoneNumber", "Enter the sender's phone number.");
        else if (in.senderPhoneNumber().replaceAll("\\D", "").length() < 9) p.put("senderPhoneNumber", "Enter a valid phone number.");
        String fee = feeProblem(in.returnFee());
        if (fee != null) p.put("returnFee", fee);
        return p;
    }

    /** Field problems of POST /returns/{id}/send. */
    public static Map<String, String> sendProblems(String driverName, String driverPhoneNumber, String vehicleNumber) {
        Map<String, String> p = new LinkedHashMap<>();
        if (blank(driverName)) p.put("driverName", "Enter the driver's name.");
        if (blank(driverPhoneNumber)) p.put("driverPhoneNumber", "Enter the driver's phone number.");
        else if (driverPhoneNumber.replaceAll("\\D", "").length() < 9) p.put("driverPhoneNumber", "Enter a valid phone number.");
        if (blank(vehicleNumber)) p.put("vehicleNumber", "Enter the vehicle number.");
        return p;
    }

    /** A fee is 0 or more with at most two decimals; null (not sent) is fine. */
    public static String feeProblem(Double fee) {
        if (fee == null) return null;
        if (fee.isNaN() || fee.isInfinite() || fee < 0) return "Enter 0 or more.";
        if (Math.abs(fee * 100 - Math.round(fee * 100)) > 1e-6) return "Use at most two decimals.";
        return null;
    }

    public static ReturnRoute route(String s) {
        if (blank(s)) return null;
        try {
            return ReturnRoute.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the text to the sender (spec 8)

    /** No text on DRIVER (the parcel is brought to them); otherwise once, when it's ready to collect. */
    public static boolean textsSender(ReturnRoute route) {
        return route != ReturnRoute.DRIVER;
    }

    /** Never holds the reason or the note staff entered. */
    public static String readyText(String senderName, String parcelId, String station, String reason, double fee) {
        String why = REASON_SENDER_ASKED.equalsIgnoreCase(reason == null ? "" : reason.trim())
                ? "has come back as you asked" : "has come back because the delivery failed";
        String pay = fee > 0 ? "Fee to pay: GHS " + String.format(Locale.ROOT, "%.2f", fee) + "." : "Nothing to pay.";
        String name = blank(senderName) ? "" : " " + senderName.trim();
        return "Hello" + name + ", your parcel " + parcelId + " " + why + ". Collect it at " + (blank(station) ? "the station" : station) + ". " + pay;
    }

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
