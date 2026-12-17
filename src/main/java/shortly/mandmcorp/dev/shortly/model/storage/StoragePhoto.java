package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PhotoKind;

/** A photo in the private bucket (SRS 6.2). Linked to at most one item; served only through signed links. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_photos")
public class StoragePhoto {
    @Id private String id;
    private String companyId;
    private String objectKey;
    private String contentType;
    private long size;
    /** SHA-256 of the stored bytes (file integrity). */
    private String sha256;
    private PhotoKind kind;
    private Long takenAt;
    private String takenById;
    private String takenByName;
    /** The item it's on, once used (a photo can't be used twice). */
    private String itemId;
    private String incidentId;
}
