package shortly.mandmcorp.dev.shortly.model.fleet;

import java.util.Date;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** One GPS fix from the rider app's phone. Unique per (riderId, at); expires 90 days after the fix. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "rider_locations")
public class RiderLocationPoint {
    @Id private String id;
    private String riderId;
    private String companyId;
    private double lat;
    private double lng;
    private Double accuracy;
    private Double speed;
    private Double heading;
    /** Fix time from the phone, epoch ms. */
    private long at;
    /** Fix time as a Date, for the TTL index. */
    private Date atDate;
    private long receivedAt;
}
