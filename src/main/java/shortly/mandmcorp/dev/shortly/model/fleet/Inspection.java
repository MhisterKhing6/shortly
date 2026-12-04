package shortly.mandmcorp.dev.shortly.model.fleet;

import java.util.List;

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
@Document(collection = "fleet_inspections")
public class Inspection {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String vehicleId;
    private String assetId;
    private String riderId;
    private String riderName;
    private String officeId;
    private long at;
    /** Station-local day, yyyy-MM-dd. */
    private String date;
    private Double odometerKm;
    private FleetEnums.FuelLevel fuelLevel;
    private List<Item> items;
    private Readiness readiness;
    private String notes;
    private FleetEnums.Disposition disposition;
    private FleetEnums.InspectionStatus status;
    private String verifiedByName;
    private Long verifiedAt;
    private String verifierNote;
    private List<String> defectIds;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Item {
        private String key;
        private FleetEnums.ItemResult result;
        private String note;
        private String photoUrl;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Readiness {
        private Boolean ppe;
        private Boolean fit;
        private Boolean phone;
        @com.fasterxml.jackson.annotation.JsonProperty("box_secure")
        private Boolean boxSecure;
        @com.fasterxml.jackson.annotation.JsonProperty("load_ok")
        private Boolean loadOk;
        private Boolean weather;
    }
}
