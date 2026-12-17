package shortly.mandmcorp.dev.shortly.model.cc;

/** Contact centre enums (CONTACT_CENTRE_BACKEND_SPEC 2, CONTACT_CENTRE_TELEPHONY_SPEC 8). */
public final class CcEnums {
    private CcEnums() {}

    public enum TaskKind { FAILED_DELIVERY, TICKET, CALLBACK, ADDRESS_FIX, PRE_DELIVERY, STORAGE_REMINDER, FOLLOW_UP }
    public enum TaskStatus { OPEN, DONE, CANCELLED }
    public enum Direction { OUTBOUND, INBOUND }
    public enum Channel { CALL, SMS, WHATSAPP }
    public enum TicketCategory { DELAY, NOT_RECEIVED, DAMAGED, MISSING_ITEM, RIDER_CONDUCT, PAYMENT, WRONG_ADDRESS, RETURN, STATION_SERVICE, OTHER }
    public enum TicketPriority { URGENT, HIGH, NORMAL, LOW }
    public enum TicketStatus { OPEN, WAITING_CUSTOMER, WAITING_STATION, ESCALATED, RESOLVED, CLOSED }
    public enum TicketChannel { CALL, INBOUND_CALL, SMS, WHATSAPP, STATION, SOCIAL }
    public enum EscalatedTo { STATION, HQ }
    public enum SlaState { OK, AT_RISK, BREACHED, MET, MISSED }
    public enum AgentStatus { AVAILABLE, ON_CALL, WRAP_UP, BREAK, OFFLINE }
    public enum ArticleKind { SCRIPT, ANSWER, POLICY }
    public enum QaStatus { SUBMITTED, ACKNOWLEDGED, DISPUTED, UPHELD, REVISED }

    // ---- Telephony ----
    public enum CallStatus { INITIATED, RINGING, QUEUED, OFFERED, IN_PROGRESS, COMPLETED, NO_ANSWER, BUSY, FAILED, CANCELLED, MISSED, AFTER_HOURS }
    public enum AgentMode { BROWSER, PHONE }
    public enum HangupBy { AGENT, CUSTOMER, SYSTEM }
    public enum OfferResult { ANSWERED, DECLINED, TIMED_OUT, CANCELLED }
}
