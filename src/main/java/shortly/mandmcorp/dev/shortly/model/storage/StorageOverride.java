package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideStatus;

/** A supervisor approval (SRS 3.1). Single use: USED once the action it allows happens. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_overrides")
public class StorageOverride {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private OverrideKind kind;
    private String bookingId;
    private String bookingRef;
    @Builder.Default private List<String> itemIds = new ArrayList<>();
    private String reason;
    private OverrideStatus status;
    private long requestedAt;
    private String requestedById;
    private String requestedByName;
    private Long decidedAt;
    private String decidedById;
    private String decidedByName;
    private String note;
    private Long usedAt;
    private String usedFor;
}
