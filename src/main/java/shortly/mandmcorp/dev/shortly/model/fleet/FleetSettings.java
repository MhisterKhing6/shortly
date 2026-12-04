package shortly.mandmcorp.dev.shortly.model.fleet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Fleet rules, one document per company (id = companyId, or "default" for legacy users). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_settings")
public class FleetSettings {
    @Id
    @JsonIgnore
    private String id;

    @Builder.Default private FleetEnums.InspectionPolicy inspectionPolicy = FleetEnums.InspectionPolicy.BLOCK;
    @Builder.Default private Double repairApprovalLimit = 500.0;
    @Builder.Default private Integer expiryReminderDays = 30;
    @Builder.Default private Integer defaultServiceIntervalKm = 3000;
    @Builder.Default private Integer defaultServiceIntervalDays = 90;
    @Builder.Default private String afterHoursStart = "20:00";
    @Builder.Default private String afterHoursEnd = "06:00";
    @Builder.Default private Integer fuelVarianceThresholdPct = 25;

    @JsonIgnore private Long updatedAt;
    @JsonIgnore private String updatedByName;

    public static FleetSettings defaults(String id) {
        FleetSettings s = FleetSettings.builder().build();
        s.setId(id);
        return s;
    }
}
