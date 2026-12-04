package shortly.mandmcorp.dev.shortly.model.fleet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Coaching log entry about a rider's habit. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_observations")
public class RiderObservation {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String riderId;
    private String riderName;
    private String officeId;
    private String habit;
    private String note;
    private FleetEnums.ObservationAction action;
    private Long at;
    private String byName;
    @JsonIgnore private String byId;
    private Long createdAt;
}
