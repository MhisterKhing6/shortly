package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Storage Hub audit log (FR-020, SRS 8.4). Append-only. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_audit")
public class StorageAudit {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private long at;
    private String actorId;
    private String actorName;
    private String action;
    private String target;
    private String detail;
    private String ip;
}
