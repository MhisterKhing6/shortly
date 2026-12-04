package shortly.mandmcorp.dev.shortly.model.fleet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A vehicle or rider document (insurance, roadworthy, licence...). Never deleted; renewals set replacedById. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "fleet_documents")
public class FleetDocument {
    @Id private String id;
    @JsonIgnore private String companyId;
    /** Station of the vehicle or rider, for manager scoping. */
    private String officeId;
    private FleetEnums.OwnerType ownerType;
    private String ownerId;
    private String ownerName;
    private FleetEnums.DocType docType;
    private String number;
    private Long issuedOn;
    private Long expiresOn;
    private String fileUrl;
    private String verifiedByName;
    @JsonIgnore private String verifiedById;
    private Long verifiedAt;
    private String replacedById;
}
