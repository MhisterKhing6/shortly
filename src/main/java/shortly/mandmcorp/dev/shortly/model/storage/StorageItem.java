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
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PhotoKind;

/** One separately identifiable piece of luggage (FR-005 to FR-010). Its location changes only by move. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_items")
public class StorageItem {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private String bookingId;
    private String bookingRef;
    private String customerName;
    /** SH-{facility code}{facility number}-{booking seq}-{item number}; never reused (FR-006). */
    private String ref;
    private int number;
    private String category;
    private String description;
    private String size;
    private String colour;
    private String brand;
    private String sealNumber;
    private Condition condition;
    @Builder.Default private List<PhotoRef> photos = new ArrayList<>();
    private ItemStatus status;
    private String locationId;
    private String holdReason;
    /** Item label QR token (sq_...). */
    private String qrToken;
    private Long receivedAt;
    private String receivedById;
    private String receivedByName;
    private Long releasedAt;
    private String releasedToName;
    private Long labelPrintedAt;
    private String openIncidentId;
    private Long createdAt;
    private Long updatedAt;
    @Transient private String locationPath;
    @Transient private Long dueAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Condition {
        private String grade;
        @Builder.Default private List<String> flags = new ArrayList<>();
        private boolean padlocked;
        private String notes;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PhotoRef {
        private String id;
        private PhotoKind kind;
        private Long takenAt;
        private String takenById;
        private String takenByName;
        /** Signed link, 5 minutes (responses only; never stored). */
        @Transient private String url;
    }
}
