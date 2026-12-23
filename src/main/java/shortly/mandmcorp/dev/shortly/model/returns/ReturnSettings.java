package shortly.mandmcorp.dev.shortly.model.returns;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A station's return fee (RETURNS_BACKEND_SPEC 4 and 9). _id = officeId. 0 until a manager sets it. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "parcel_return_settings")
public class ReturnSettings {
    @Id
    private String officeId;
    private String companyId;
    private double returnFee;
    private Long updatedAt;
    private String updatedByName;
}
