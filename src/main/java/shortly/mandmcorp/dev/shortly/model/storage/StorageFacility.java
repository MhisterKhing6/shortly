package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A site where items are accepted and stored (FR-001). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_facilities")
public class StorageFacility {
    @Id private String id;
    private String companyId;
    private String name;
    /** 2-6 letters or numbers, unique in the organisation; starts every item ref. */
    private String code;
    /** 2-digit facility number in item refs (SH-LGN01-...), given in order of creation. */
    private int number;
    private String address;
    private String phone;
    private String openingHours;
    @Builder.Default private String timezone = "Africa/Accra";
    /** INSTITUTION, PROVIDER or JOINT (SRS 1.5). */
    @Builder.Default private String operatingModel = "JOINT";
    /** ParcelFlow station linked to this facility (its manager supervises here by default). */
    private String officeId;
    @Builder.Default private boolean active = true;
    private StoragePolicy policy;
    private Long createdAt;
    private Long updatedAt;
}
