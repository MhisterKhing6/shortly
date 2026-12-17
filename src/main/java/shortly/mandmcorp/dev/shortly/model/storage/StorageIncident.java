package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.IncidentStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.Severity;

/** An exception (FR-019, SRS 4.4): damage, missing item, seal mismatch, wrong item, disputed collection... */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_incidents")
public class StorageIncident {
    @Id private String id;
    private String companyId;
    private String facilityId;
    /** EX-{4-digit sequence}, per organisation. */
    private String ref;
    private String category;
    private String description;
    @Builder.Default private List<String> itemIds = new ArrayList<>();
    /** Printed refs of itemIds, same order. */
    private List<String> itemRefs;
    private String bookingId;
    private String bookingRef;
    @Builder.Default private List<String> evidencePhotoIds = new ArrayList<>();
    private Severity severity;
    private IncidentStatus status;
    private long openedAt;
    private String openedById;
    private String openedByName;
    @Builder.Default private List<Action> actions = new ArrayList<>();
    private String resolution;
    private String resolvedItemStatus;
    private Long resolvedAt;
    private String resolvedById;
    private String resolvedByName;
    private Long closedAt;
    private String closedByName;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Action {
        private long at;
        private String byId;
        private String byName;
        private String note;
        @Builder.Default private List<String> evidencePhotoIds = new ArrayList<>();
        private IncidentStatus status;
    }
}
