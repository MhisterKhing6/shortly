package shortly.mandmcorp.dev.shortly.model.fleet;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_work_orders")
public class WorkOrder {
    @Id private String id;
    @JsonIgnore private String companyId;
    private String ref;
    private String vehicleId;
    private String assetId;
    private String officeId;
    private FleetEnums.WorkOrderKind kind;
    private List<String> defectIds;
    private String description;
    private String vendorName;
    private String vendorPhone;
    private Double quoteAmount;
    private String quoteUrl;
    private Boolean emergency;
    private FleetEnums.WorkOrderStatus status;
    private boolean needsAdminApproval;
    private String approvedByName;
    private Long approvedAt;
    private String rejectionReason;
    private Long sentAt;
    private Long returnedAt;
    private List<Part> parts;
    private Double labourCost;
    private Double totalCost;
    private String invoiceUrl;
    private Long warrantyUntil;
    private Double odometerKm;
    private String verifiedByName;
    private Long verifiedAt;
    private String verificationNote;
    private String cancelReason;
    /** PREVENTIVE only: when the service fell due (date and km), snapshot at creation for on-time reporting. */
    private Long serviceDueAt;
    private Double serviceDueKm;
    private Long createdAt;
    private String createdByName;
    @JsonIgnore private String createdById;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Part {
        private String name;
        private Double qty;
        private Double unitCost;
    }
}
