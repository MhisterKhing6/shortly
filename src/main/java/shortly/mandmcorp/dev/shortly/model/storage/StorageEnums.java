package shortly.mandmcorp.dev.shortly.model.storage;

/** Value sets of the Storage Hub (STORAGE_HUB_BACKEND_SPEC, SRS Appendix A). */
public final class StorageEnums {

    private StorageEnums() {}

    public enum ItemStatus {
        EXPECTED, RECEIVED, IN_STORAGE, MOVEMENT_PENDING, READY_FOR_COLLECTION,
        ON_HOLD, MISSING, DAMAGED_REVIEW, RELEASED, DECLINED
    }

    public enum BookingStatus { ACTIVE, PART_RELEASED, CLOSED, CANCELLED }

    /** What someone can do in the hub; separate from the platform role. A person can hold several. */
    public enum StorageRole { INTAKE, STOREKEEPER, RELEASE, SUPERVISOR, ADMIN, AUDITOR }

    public enum LocationKind { ZONE, ROOM, RACK, SHELF, BAY }

    public enum PhotoKind { OVERALL, DETAIL, DAMAGE, SEAL, LABEL, EVIDENCE, OTHER }

    public enum ItemSize { SMALL, MEDIUM, LARGE, XL }

    public enum FeeMode { NONE, FLAT_PER_ITEM, BY_SIZE }

    public enum PaymentMethod { CASH, MOMO, CARD, WAIVER, REFUND }

    public enum AuthorisationSource { STAFF_WITH_OWNER, WRITTEN_LETTER, STUDENT_LINK }

    public enum OverrideKind { RELEASE, REVERSE_RELEASE, LIFT_HOLD, WAIVE_FEES, DELETE_REQUEST }

    public enum OverrideStatus { PENDING, APPROVED, REJECTED, USED }

    public enum IncidentStatus { OPEN, INVESTIGATING, RESOLVED, CLOSED }

    public enum Severity { LOW, MEDIUM, HIGH }

    public enum EventType {
        BOOKED, RECEIVED, PHOTO_ADDED, LABEL_PRINTED,
        PLACED, MOVED,
        STATUS_CHANGED, COUNTED,
        EXCEPTION_OPENED, EXCEPTION_RESOLVED,
        RELEASED, RELEASE_REVERSED,
        CORRECTION, DETAILS_EDITED
    }

    public enum ReceiptKind { INTAKE, RELEASE }

    public enum CountStatus { OPEN, FINISHED }

    public enum StaffSource { PARCELFLOW, STORAGE }

    public enum CollectorType { OWNER, REPRESENTATIVE }

    /** Where a booking stands against its due date, in the facility's timezone. */
    public enum DueState { OK, SOON, DUE_TODAY, OVERDUE, ABANDONED }
}
