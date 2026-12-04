package shortly.mandmcorp.dev.shortly.model.fleet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_transfers")
public class VehicleTransfer {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String vehicleId;
    private String assetId;
    private String fromOfficeId;
    private String fromOfficeName;
    private String toOfficeId;
    private String toOfficeName;
    private String reason;
    private String transporterName;
    private Double odometerKm;
    private FleetEnums.FuelLevel fuelLevel;
    private String condition;
    private String accessories;
    private FleetEnums.TransferStatus status;
    /** Vehicle status before it went IN_TRANSIT, restored on reject. */
    @JsonIgnore private FleetEnums.VehicleStatus previousStatus;
    @JsonIgnore private String previousStatusReason;
    private Long sentAt;
    private String sentByName;
    @JsonIgnore private String sentById;
    private Long receivedAt;
    private String receivedByName;
    @JsonIgnore private String receivedById;
    private Double receivedOdometerKm;
    private String receiveNote;
    private String discrepancy;
}
