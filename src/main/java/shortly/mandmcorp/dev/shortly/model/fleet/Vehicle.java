package shortly.mandmcorp.dev.shortly.model.fleet;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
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
@Document(collection = "fleet_vehicles")
public class Vehicle {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private String assetId;
    private FleetEnums.VehicleType type;
    private String make;
    private String model;
    private Integer year;
    private String colour;
    private String plateNumber;
    private String chassisNumber;
    private String engineNumber;
    private Long acquiredOn;
    private Double purchasePrice;
    private FleetEnums.Ownership ownership;
    private String financier;
    private String officeId;
    private String officeName;
    private FleetEnums.VehicleStatus status;
    private String statusReason;
    private String trackerId;
    private String trackerImei;
    @Builder.Default
    private Double odometerKm = 0.0;
    private Double lastServiceKm;
    private Long lastServiceAt;
    private Integer serviceIntervalKm;
    private Integer serviceIntervalDays;
    private Integer expectedLifeKm;
    private Integer expectedLifeMonths;
    private String defaultRiderId;
    private String defaultRiderName;
    private String currentRiderId;
    private String currentRiderName;
    private List<String> photos;
    private String notes;

    /** Required vehicle documents that are expired or missing. Computed on read, never stored. */
    @Transient
    private List<FleetEnums.DocType> docsBlocking;

    private Long createdAt;
    private Long updatedAt;
    @JsonIgnore private String createdById;
    private String createdByName;
}
