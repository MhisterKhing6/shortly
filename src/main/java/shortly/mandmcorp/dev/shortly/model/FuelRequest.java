package shortly.mandmcorp.dev.shortly.model;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.enums.FuelRequestStatus;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fuel_requests")
public class FuelRequest {

    @Id
    private String id;

    private FuelRequestStatus status = FuelRequestStatus.PENDING;

    private RiderInfo riderInfo;

    private String officeId;

    /** Owning company (older requests may lack it; they're matched through their station). */
    private String companyId;

    private String station;

    private String notes;

    private String tank;

    private Double amount;

    private String fuleStationPhoneNumber;

    private String attendantPhoneNumber;

    /** Fleet link (SOP Vol. 7 Part G): the vehicle fuelled, its odometer, litres and receipt. */
    private String vehicleId;
    private Double odometerKm;
    private Double litres;
    private String receiptUrl;
    /** Fleet fuel entry created when the request was paid with the vehicle details. */
    private String fuelEntryId;

    @CreatedDate
    private Long createdAt;

    @LastModifiedDate
    private Long updatedAt;
}
