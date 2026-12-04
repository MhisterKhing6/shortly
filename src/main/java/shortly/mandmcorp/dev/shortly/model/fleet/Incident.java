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
@Document(collection = "fleet_incidents")
public class Incident {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String ref;
    private FleetEnums.IncidentType type;
    private String vehicleId;
    private String assetId;
    private String riderId;
    private String riderName;
    private String officeId;
    private Long at;
    private Double latitude;
    private Double longitude;
    private String locationText;
    private String description;
    private String injuries;
    private Boolean emergencyCalled;
    private Boolean policeReported;
    private String policeRef;
    private String insuranceRef;
    private String thirdParties;
    private String witnesses;
    private List<String> photos;
    /** Live while OPEN (filled on read); the stored snapshot after handover. */
    private List<ParcelOnBoard> parcelsOnBoard;
    private Double cashOnHand;
    private FleetEnums.IncidentStatus status;
    private Handover handover;
    private String workOrderId;
    private String defectId;
    private String outcome;
    private String lessons;
    private Long closedAt;
    private String closedByName;
    private String reportedByName;
    @JsonIgnore private String reportedById;
    private List<Note> notes;

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class ParcelOnBoard {
        private String assignmentId;
        private String parcelId;
        private String receiverName;
        private Double amount;
    }

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Handover {
        private String toRiderId;
        private String toRiderName;
        private List<String> parcelIds;
        private Double cashAmount;
        private Long at;
        private String byName;
        private String note;
        /** False until the cash has been moved in the driver-money ledger (second step). */
        private boolean ledgerApplied;
    }

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Note {
        private Long at;
        private String byName;
        private String text;
    }
}
