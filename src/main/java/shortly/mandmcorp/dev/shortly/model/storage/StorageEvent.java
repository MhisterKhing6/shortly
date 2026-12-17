package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.EventType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;

/** A custody event (FR-011, FR-012). Append-only: the code only ever inserts these (BR-08). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_events")
public class StorageEvent {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private String itemId;
    private String itemRef;
    private String bookingId;
    private EventType type;
    private long at;
    private String byId;
    private String byName;
    private String fromLocationId;
    private String toLocationId;
    private ItemStatus fromStatus;
    private ItemStatus toStatus;
    private String note;
    private String correctsEventId;
    private String deviceId;
}
