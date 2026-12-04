package shortly.mandmcorp.dev.shortly.model.fleet;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Custody record: a vehicle checked out to a rider, then returned. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_checkouts")
public class VehicleCheckout {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String vehicleId;
    private String assetId;
    private String riderId;
    private String riderName;
    private String officeId;
    private String inspectionId;
    private FleetEnums.CheckoutStatus status;
    /** Station-local day of check-out, yyyy-MM-dd. */
    private String date;
    private Long outAt;
    private Double outOdometerKm;
    private FleetEnums.FuelLevel outFuelLevel;
    private String outCondition;
    private boolean keysIssued;
    private List<String> equipment;
    private boolean afterHoursApproved;
    private String afterHoursReason;
    private String override;
    private String issuedByName;
    @JsonIgnore private String issuedById;
    private Long inAt;
    private Double inOdometerKm;
    private FleetEnums.FuelLevel inFuelLevel;
    private String inCondition;
    private Boolean keysReturned;
    private String receivedByName;
    @JsonIgnore private String receivedById;
    private String newDefectId;
}
