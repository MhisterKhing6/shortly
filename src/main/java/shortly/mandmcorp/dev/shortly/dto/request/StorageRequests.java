package shortly.mandmcorp.dev.shortly.dto.request;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.AuthorisationSource;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.CollectorType;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.LocationKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.OverrideKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PaymentMethod;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules;

/** Request bodies of the Storage Hub (/api-storage). */
public final class StorageRequests {

    private StorageRequests() {}

    /** Photo ids sent as ["id", ...] or [{"id": ...}] / [{"photoId": ...}]. */
    static List<String> photoIds(List<?> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (Object o : raw) {
            if (o instanceof String s) out.add(s);
            else if (o instanceof Map<?, ?> m) {
                Object id = m.get("photoId") != null ? m.get("photoId") : m.get("id");
                if (id != null) out.add(id.toString());
            }
        }
        return out;
    }

    public record CustomerInput(String name, String phone, String email, String studentId, String institution, String hall) {}

    @Data
    @NoArgsConstructor
    public static class NewItem {
        private String category;
        private String description;
        private String size;
        private String colour;
        private String brand;
        private String sealNumber;
        private StorageItem.Condition condition;
        private List<String> photoIds = new ArrayList<>();
        private String locationId;

        /** The frontend may send the photos themselves; only their ids are used. */
        public void setPhotos(List<Object> photos) {
            this.photoIds = photoIds(photos);
        }
    }

    public record PaymentInput(Double amount, PaymentMethod method, String reference, String note, String overrideId) {}

    @Data
    @NoArgsConstructor
    public static class NewBooking {
        private String idempotencyKey;
        private String facilityId;
        private String customerId;
        private CustomerInput customer;
        private List<NewItem> items = new ArrayList<>();
        private StorageBooking.Consent consent;
        private Long dueAt;
        private String notes;
        private PaymentInput payment;
    }

    public record BookingUpdate(Long dueAt, String notes, CustomerInput customer) {}

    public record ReasonBody(String reason) {}

    @Data
    @NoArgsConstructor
    public static class ReceiveBody {
        private StorageItem.Condition condition;
        private List<String> photoIds = new ArrayList<>();
        private String sealNumber;

        public void setPhotos(List<Object> photos) {
            this.photoIds = photoIds(photos);
        }
    }

    public record MoveBody(String toLocationId, String scannedCode, String note, String countId) {}

    public record StatusBody(ItemStatus status, String reason, String overrideId) {}

    public record PhotoBody(String photoId) {}

    public record CorrectionBody(String eventId, String note, String locationId) {}

    public record ReverseReleaseBody(String reason, String overrideId) {}

    public record ItemIdsBody(List<String> itemIds) {}

    public record AuthorisationBody(String name, String phone, String idType, String idLast4, String relationship,
                                    List<String> itemIds, Long validFrom, Long validUntil, AuthorisationSource source) {}

    public record Acknowledgement(String typedName, Long acceptedAt) {}

    public record ReleaseInput(List<String> itemIds, CollectorType collectorType, String authorisationId, String collectorName,
                               String idType, String idLast4, boolean idChecked, String otp, String overrideId,
                               List<StorageRules.ItemCheck> checks, Acknowledgement acknowledgement) {}

    public record OverrideBody(OverrideKind kind, String bookingId, List<String> itemIds, String reason) {}

    public record DecisionBody(Boolean approve, String note) {}

    public record IncidentBody(String category, String description, List<String> itemIds, String bookingId, List<String> evidencePhotoIds) {}

    public record IncidentActionBody(String note, List<String> evidencePhotoIds, String status) {}

    public record ResolveBody(String resolution, ItemStatus itemStatus, String locationId) {}

    public record CountBody(String facilityId, List<String> locationIds) {}

    public record ScanBody(String code, String locationId) {}

    public record ExportBody(String report, String facilityId, Long from, Long to, Integer rows) {}

    public record LocationBody(String facilityId, String parentId, LocationKind kind, String name, String code,
                               Integer capacity, Boolean active) {}

    public record StaffBody(String name, String phone, String email, List<StorageRole> roles, List<String> facilityIds, Boolean active) {}
}
