package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A student / customer (FR-003), found by phone within the organisation. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_customers")
public class StorageCustomer {
    @Id private String id;
    private String companyId;
    private String name;
    /** +233... */
    private String phone;
    private String email;
    private String studentId;
    private String institution;
    private String hall;
    private Long createdAt;
    private Long updatedAt;
}
