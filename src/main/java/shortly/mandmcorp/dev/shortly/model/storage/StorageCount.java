package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.CountStatus;

/** A physical stock count (FR-022). expected is a snapshot taken at the start. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_counts")
public class StorageCount {
    @Id private String id;
    private String companyId;
    private String facilityId;
    /** The locations chosen. */
    @Builder.Default private List<String> locationIds = new ArrayList<>();
    /** Readable paths of locationIds, same order ("Zone A › Rack 2"). Filled when read. */
    @Transient private List<String> locationNames;
    /** The chosen locations and everything under them. */
    @Builder.Default private List<String> scopeLocationIds = new ArrayList<>();
    @Builder.Default private List<Line> expectedItems = new ArrayList<>();
    private int expected;
    @Builder.Default private List<Line> scans = new ArrayList<>();
    private CountStatus status;
    private long startedAt;
    private String startedById;
    private String startedByName;
    private Long finishedAt;
    private String finishedByName;
    private Report report;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Line {
        private String itemId;
        private String ref;
        /** Where the item is recorded. */
        private String locationId;
        /** Where it was found (scans). */
        private String foundLocationId;
        private Long at;
        private String byName;
        private String note;
        /** The item's status when the count finished (on report lines). */
        private String status;
        // Filled when read, from the item and the facility's locations:
        @Transient private String category;
        @Transient private String description;
        /** Missing items: where the item should have been. */
        @Transient private String locationPath;
        /** Where the item is recorded. */
        @Transient private String recordedPath;
        /** Where it was scanned. */
        @Transient private String foundPath;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Report {
        @Builder.Default private List<Line> matched = new ArrayList<>();
        @Builder.Default private List<Line> missing = new ArrayList<>();
        @Builder.Default private List<Line> misplaced = new ArrayList<>();
        @Builder.Default private List<Line> unexpected = new ArrayList<>();
    }
}
