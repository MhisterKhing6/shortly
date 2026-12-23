package shortly.mandmcorp.dev.shortly.model.returns;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnAction;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnRoute;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnStatus;

/** A parcel going back to its sender (RETURNS_BACKEND_SPEC 2.1). history is append-only. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "parcel_returns")
public class ParcelReturn {
    @Id
    private String id;
    private String companyId;
    private String parcelId;
    /** Set while the return is open (unique index), removed when it's handed over or cancelled. */
    private String openParcelId;

    private ReturnStatus status;
    private ReturnRoute route;
    private String reason;
    private String note;

    private String fromOfficeId;
    private String fromOfficeName;
    private String toOfficeId;
    private String toOfficeName;

    private String senderName;
    private String senderPhoneNumber;
    private String receiverName;
    private String parcelDescription;

    private String driverName;
    private String driverPhoneNumber;
    private String vehicleNumber;

    private Long startedAt;
    private String startedByName;
    private Long sentAt;
    private Long arrivedAt;
    private Long closedAt;
    private Long senderTextedAt;

    /** GHS the sender pays at handover, copied from the starting station's setting. 0 = free. */
    private double returnFee;
    private Double feePaid;
    private String collectedByName;
    private String collectedByPhone;
    private String cancelReason;
    /** The counter-collection row of a paid fee. */
    private String counterCollectionId;

    @Builder.Default
    private List<HistoryEntry> history = new ArrayList<>();

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HistoryEntry {
        private long at;
        private ReturnAction action;
        private String byName;
    }

    public boolean isOpen() {
        return status != ReturnStatus.HANDED_OVER && status != ReturnStatus.CANCELLED;
    }
}
