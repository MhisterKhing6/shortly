package shortly.mandmcorp.dev.shortly.model;

import java.util.List;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.Data;
import shortly.mandmcorp.dev.shortly.enums.DeliveryStatus;

@Data
@Document(collection = "delivery_assignmentsss")
@CompoundIndexes({
    @CompoundIndex(name = "rider_status_idx", def = "{'riderInfo.riderId': 1, 'status': 1}"),
    @CompoundIndex(name = "office_status_idx", def = "{'officeId': 1, 'status': 1}"),
    @CompoundIndex(name = "office_payed_idx", def = "{'officeId': 1, 'payed': 1}"),
    @CompoundIndex(name = "rider_phone_status_idx", def = "{'riderInfo.riderId': 1, 'parcels.receiverPhoneNumber': 1, 'status': 1}"),
    @CompoundIndex(name = "office_assigned_idx", def = "{'officeId': 1, 'assignedAt': -1}")
})
public class DeliveryAssignments {
    @Id
    private String assignmentId;

    private RiderInfo riderInfo;

    List<ParcelInfo> parcels;
    //private ParcelInfo parcelInfo;

    @Indexed
    private String officeId;

    @Indexed
    private String companyId;

    @Indexed
    private DeliveryStatus status;

    @Indexed
    private long assignedAt;
    private long acceptedAt;
    private long completedAt;
    private String payementMethod;

    private boolean payed;

    private String confirmationCode;

    private double amount;

    private double inboundCost;

    private double deliveryCost;

    private String returnReason;

    private double amountPayed;

    private long payedAt;

    private String payedTo;

    /** True when parcels were assigned under the fleet WARN policy to a rider who wasn't ready (audit). */
    private Boolean fleetOverride;

    /** Set when parcels were assigned under the HR training WARN policy to a rider not yet signed off. */
    private String trainingOverrideReason;

    /** Planned stop order sent with the latest assignment batch of the day. */
    private RoutePlan routePlan;

    // Reconciliation detail (what the manager recorded per parcel)
    private Double expectedAmount;
    private Double varianceAmount;
    private List<ReconciliationLine> reconciliationLines;
    private String reconciledById;
    private String reconciledByName;
    private Long reconciledAt;

    /** Parcels taken off this assignment (reassigned or removed), kept for the history. */
    private List<RemovedParcel> removedParcels;

    @lombok.Data
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class RemovedParcel {
        private String parcelId;
        private String reason;
        private long removedAt;
    }
    
    @CreatedDate
    private Long createdAt;

    @LastModifiedDate
    private Long updatedAt;
}