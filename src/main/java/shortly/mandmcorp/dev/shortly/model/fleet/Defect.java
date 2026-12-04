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
@Document(collection = "fleet_defects")
public class Defect {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String ref;
    private String vehicleId;
    private String assetId;
    private String officeId;
    private String reportedById;
    private String reportedByName;
    private Long reportedAt;
    private FleetEnums.DefectSource source;
    private FleetEnums.DefectCategory category;
    private FleetEnums.Severity severity;
    private String description;
    private List<String> photos;
    /** Inspection checklist item that raised it (source INSPECTION), used to avoid duplicates. */
    private String itemKey;
    /** Rider the defect is held against (CHECK_IN damage): the rider who had the vehicle. */
    private String riderId;
    private String riderName;
    private FleetEnums.DefectDisposition disposition;
    private String dispositionByName;
    private String dispositionNote;
    private FleetEnums.DefectStatus status;
    private String workOrderId;
    private Long closedAt;
    private String closedByName;
    private String closeNote;
    private String repeatOfId;
}
