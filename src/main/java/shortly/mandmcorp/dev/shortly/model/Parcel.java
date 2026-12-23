package shortly.mandmcorp.dev.shortly.model;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.Data;
import shortly.mandmcorp.dev.shortly.enums.CallCenterCallOutCome;
import shortly.mandmcorp.dev.shortly.enums.ParcelStatus;
import shortly.mandmcorp.dev.shortly.enums.ParcelTypes;

@Data
@Document(collection = "parcelss")
@CompoundIndexes({
    @CompoundIndex(name = "office_delivered_idx", def = "{'officeId': 1, 'isDelivered': 1, 'createdAt': -1}"),
    @CompoundIndex(name = "office_homedelivery_idx", def = "{'officeId': 1, 'homeDelivery': 1, 'isDelivered': 1}"),
    @CompoundIndex(name = "office_called_idx", def = "{'officeId': 1, 'hasCalled': 1}"),
    @CompoundIndex(name = "search_parcels_idx", def = "{'officeId': 1, 'isPOD': 1, 'isDelivered': 1, 'isParcelAssigned': 1, 'hasCalled': 1}")
})
public class Parcel {
    @Id
    private String parcelId;

    /**
     * Human-friendly unique identifier encoded into the parcel barcode,
     * e.g. {@code PARCEL-2026-000123}. Either supplied by the user (if unique)
     * or auto-generated. Sparse so historical parcels without a barcode remain valid.
     */
    @Indexed(unique = true, sparse = true)
    private String barCode;

    private String parcelDescription;
    private boolean isPOD;
    private boolean isDelivered;
    private boolean isParcelAssigned;
    private double inboundCost;
    private boolean isFragile;
    private double deliveryCost;
    private double storageCost;
    private boolean  hasCalled;
    private boolean pickedUp;

    @Indexed
    private String driverId;

    @Indexed
    private String officeId;

    @Indexed
    private String companyId;
    private String paymentMethod;
    private String driverName;
    private String driverPhoneNumber;
    private String vehicleNumber;
    private String senderName;
    private String senderPhoneNumber;
    private String receiverName;
    private String receiverAddress;
    private String recieverPhoneNumber;

    // Delivery location (drop-off pin). All nullable: older parcels, pickup parcels and
    // intake during a Google Maps outage have none.
    private Double receiverLatitude;
    private Double receiverLongitude;
    private String receiverLocationName;
    private String receiverPlaceId;
    private shortly.mandmcorp.dev.shortly.enums.LocationSource receiverLocationSource;

    // Pickup pin: where the rider collects the parcel from the sender (pickup requests).
    private Double pickupLatitude;
    private Double pickupLongitude;
    private String pickupLocationName;
    private String pickupPlaceId;
    private shortly.mandmcorp.dev.shortly.enums.LocationSource pickupLocationSource;
    private String alternativePhoneNumber;
    private String shelfName;
    private boolean inboudPayed;
    private String shelfId;
    private boolean homeDelivery;
    private int returnCount = 0;
    private String riderId;
    private RiderInfo riderInfo;

    private ParcelTypes typeofParcel = ParcelTypes.PARCEL;
    
    //for online
    private double ItemCost;
    private OfficeInfo from;
    private OfficeInfo to;
    private String fromOfficeId;
    private String toOfficeId;
    private boolean hasArrivedAtOffice = false;
    private boolean isItemOwnerPaid = false;
    //for transfer
    private boolean parcelTransfer = false;
    //For pickup
    private String pickupAddress;
    private String pickupContactName;
    private String pickupContactPhoneNumber;
    private String pickupInstructions;
    private String deliveryAddress;
    private String deliveryContactName;
    private String deliveryContactPhoneNumber;
    private String specialInstructions;
    private double pickUpCost;
    private ParcelStatus parcelStatus = ParcelStatus.RECEIVED;

    /** Counter payment recorded when the customer collected the parcel at the station. */
    private CounterPayment counterPayment;
    /** POD item value was collected at the counter (owed on to the sender/vendor until itemOwnerPaid). */
    private boolean podCollected;
    private Long podCollectedAt;

    // Driver who brought the parcel in (driver payments)
    private String driverRecordId;
    private String tripId;

    /** The one active rider assignment holding this parcel; cleared on deliver, return or removal. */
    @Indexed
    private String activeAssignmentId;

    // Customer-booked delivery (paid online)
    private Double deliveryPrepaidAmount;
    private String deliveryPaymentReference;
    private String customerDeliveryRequestId;
    /** Customer-booked delivery for parcels not yet arrived: deliver on/at once they have. */
    private String scheduledDeliveryDate;
    private String scheduledDeliveryTime;

    // Delivery pricing (5c): server figures at intake; deliveryCost is what was charged.
    private Double distanceKm;
    /** ROAD or ESTIMATE. */
    private String distanceSource;
    private Double suggestedDeliveryCost;
    private Integer pricingTableVersion;
    private String pricingZone;
    /** Review bucket: zone:<name>, band:<upToKm>, band:over or per_km. */
    private String pricingBucketKey;
    private shortly.mandmcorp.dev.shortly.enums.PriceOverrideReason priceOverrideReason;
    /** Staff member who registered the parcel. */
    private String registeredById;
    private String registeredByName;
    
    private java.util.List<String> imageUrls;

    //vendor
    private String vendorName;
    @Indexed
    private String vendorId;
    private double vendorDeliveryFee;
    private int numberOfItems;
    private int itemQuantity;
    private double parcelWeight;
    private boolean isVendorPayed;
    
    // ---- Return to the sender (RETURNS_BACKEND_SPEC)
    /** The parcel's return to its sender: {returnId, status}; null when there is none or it was cancelled. Kept after HANDED_OVER. */
    private shortly.mandmcorp.dev.shortly.model.returns.ReturnToSender returnToSender;
    /**
     * A rider brought it back undelivered and nobody has decided yet (set on the rider's RETURNED, cleared by
     * "Deliver again"). Null on parcels from before this field: those count as returned when returnCount > 0.
     * Not the same as a return to the sender, and never cleared from the rider's own records.
     */
    private Boolean returned;
    private Long returnedAt;
    /** The rider's reason, copied from the assignment. */
    private String returnedReason;
    /** The recipient told the contact centre they don't want it (REFUSED outcome); cleared by "Deliver again". */
    private Long refusedAt;
    private String refusalDetail;

    @CreatedDate
    private Long createdAt;

    @LastModifiedDate
    private Long updatedAt;

    //caller details
    private String callerName;
    private String callerPhoneNumber;
    private String notes; // Any additional notes about the call
    private boolean hasCallCenterSpokenToClient;
    private CallCenterCallOutCome callOutCome;
    private String callCenterRemark;
}
