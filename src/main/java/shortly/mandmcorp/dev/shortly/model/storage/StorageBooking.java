package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.DueState;

/** A student's storage transaction covering one or more items (FR-004). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_bookings")
public class StorageBooking {
    @Id private String id;
    private String companyId;
    private String facilityId;
    /** SH-{year}-{5-digit sequence}. */
    private String ref;
    /** Organisation-wide booking sequence (also in item refs). */
    private long seq;
    private String customerId;
    /** Derived with bookingStatusOf whenever items change; never set by hand. */
    private BookingStatus status;
    private int itemCount;
    private int heldCount;
    private int releasedCount;
    private Long startAt;
    private Long dueAt;
    private Long createdAt;
    private String createdById;
    private String createdByName;
    private Consent consent;
    /** From the policy at intake (baseFeeOf). */
    private double baseFee;
    private String notes;
    /** Public receipt link token (rc_...). */
    private String receiptToken;
    private String idempotencyKey;
    private Long cancelledAt;
    private String cancelReason;
    /** When the booking became CLOSED (the receipt link stops 90 days later). */
    private Long closedAt;
    private Long updatedAt;
    /** The customer, masked for roles that can't see contacts (responses only). */
    @Transient private StorageCustomer customer;
    @Transient private Double lateFee;
    @Transient private Double feesDue;
    @Transient private Double paid;
    @Transient private DueState dueState;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Consent {
        private String termsVersion;
        private Long acceptedAt;
        /** How the student accepted, e.g. AT_DESK, PAPER or STUDENT_LINK. */
        private String method;
        private boolean prohibitedDeclared;
        private String typedName;
    }
}
