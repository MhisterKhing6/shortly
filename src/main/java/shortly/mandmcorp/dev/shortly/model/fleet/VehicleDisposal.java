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
@Document(collection = "fleet_disposals")
public class VehicleDisposal {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String vehicleId;
    private String officeId;
    private FleetEnums.DisposalReason reason;
    private FleetEnums.DisposalMethod method;
    private Double proceeds;
    private String buyer;
    private String notes;
    private boolean brandingRemoved;
    private boolean trackerRemoved;
    private boolean documentsRetained;
    private String evidenceUrl;
    private FleetEnums.DisposalStatus status;
    private String requestedByName;
    @JsonIgnore private String requestedById;
    private Long requestedAt;
    private String approvedByName;
    private Long approvedAt;
    private String decisionNote;
}
