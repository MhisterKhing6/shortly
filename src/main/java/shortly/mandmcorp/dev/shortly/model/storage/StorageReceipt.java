package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.CollectorType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ReceiptKind;

/** A deposit receipt or collection confirmation (FR-018). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_receipts")
public class StorageReceipt {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private String bookingId;
    private String bookingRef;
    private ReceiptKind kind;
    private long at;
    @Builder.Default private List<Line> items = new ArrayList<>();
    private String customerName;
    private CollectorType collectorType;
    private String collectorName;
    private double feesDue;
    private double paid;
    private String byName;
    /** Masked number the SMS went to. */
    private String sentTo;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Line {
        private String itemId;
        private String ref;
        private String category;
        private String description;
    }
}
