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
@Document(collection = "fleet_fuel")
public class FuelEntry {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String vehicleId;
    private String assetId;
    private String officeId;
    private String riderId;
    private String riderName;
    private Long at;
    private Double litres;
    private Double amount;
    private Double odometerKm;
    private String station;
    private String paymentMethod;
    private String receiptUrl;
    private Boolean fullTank;
    private String fuelRequestId;
    private String createdByName;
    @JsonIgnore private String createdById;
}
