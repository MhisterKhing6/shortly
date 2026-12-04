package shortly.mandmcorp.dev.shortly.model.fleet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Per-vehicle history line. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_vehicle_events")
public class VehicleEvent {
    @Id @JsonIgnore private String id;
    @JsonIgnore private String vehicleId;
    @JsonIgnore private String companyId;
    private long at;
    private FleetEnums.EventKind kind;
    private String text;
    private String byName;
    @JsonIgnore private String byId;
    /** For STATUS events: the status the vehicle moved to (downtime reporting). */
    @JsonIgnore private FleetEnums.VehicleStatus toStatus;
}
