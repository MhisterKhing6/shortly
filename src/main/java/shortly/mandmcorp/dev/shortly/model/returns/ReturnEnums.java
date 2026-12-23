package shortly.mandmcorp.dev.shortly.model.returns;

/** Return-to-sender enums (RETURNS_BACKEND_SPEC 2 and 3). */
public final class ReturnEnums {

    private ReturnEnums() {}

    public enum ReturnStatus { WAITING_TO_LEAVE, ON_THE_WAY, READY_FOR_SENDER, HANDED_OVER, CANCELLED }

    /** STATION: to another station; DRIVER: a driver brings it to the sender; COLLECT_HERE: the sender collects here. */
    public enum ReturnRoute { STATION, DRIVER, COLLECT_HERE }

    public enum ReturnAction { START, SEND, ARRIVE, HAND_OVER, CANCEL }

    /** Why a parcel may have to go back: a rider brought it back, or the recipient refused it. */
    public enum CandidateWhy { NOT_DELIVERED, REFUSED }
}
