package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.LocationKind;

/** A place in a facility's zone / room / rack / shelf / bay hierarchy (FR-010). Never deleted. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_locations")
public class StorageLocation {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private String parentId;
    private LocationKind kind;
    private String name;
    /** 1-20 letters, numbers or dashes, unique in the facility; printed on the shelf label. */
    private String code;
    /** Null = no limit. */
    private Integer capacity;
    @Builder.Default private boolean active = true;
    /** Shelf label QR token (sl_...). */
    private String qrToken;
    private Long createdAt;
    private Long updatedAt;
    /** Held items here now (responses only). */
    @Transient private Integer itemCount;
    /** "Zone A › Room A1 › Rack 2 › Shelf 3" (responses only). */
    @Transient private String path;
}
