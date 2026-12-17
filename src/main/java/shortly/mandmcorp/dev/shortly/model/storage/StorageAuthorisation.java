package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.AuthorisationSource;

/** A representative allowed to collect (BR-06, FR-016). Empty itemIds covers every item. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_authorisations")
public class StorageAuthorisation {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private String bookingId;
    private String name;
    private String phone;
    private String idType;
    private String idLast4;
    private String relationship;
    @Builder.Default private List<String> itemIds = new ArrayList<>();
    private Long validFrom;
    private Long validUntil;
    private AuthorisationSource source;
    private Long createdAt;
    private String createdById;
    private String createdByName;
    private Long revokedAt;
    private String revokedReason;
    private String revokedByName;
}
