package shortly.mandmcorp.dev.shortly.model.fleet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A rider app install that can receive push notifications. id = the FCM token. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "rider_devices")
public class RiderDevice {
    @Id private String token;
    private String riderId;
    private String platform;
    private String appVersion;
    private long registeredAt;
    private long updatedAt;
}
