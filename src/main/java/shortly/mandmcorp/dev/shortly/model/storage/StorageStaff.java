package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StaffSource;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;

/** A person's storage roles and facilities (section 2.3). Empty facilityIds = every facility. Never deleted. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_staff")
public class StorageStaff {
    @Id private String id;
    private String companyId;
    private String userId;
    private String name;
    private String phone;
    private String email;
    @Builder.Default private List<StorageRole> roles = new ArrayList<>();
    @Builder.Default private List<String> facilityIds = new ArrayList<>();
    @Builder.Default private boolean active = true;
    private StaffSource source;
    private boolean mfaEnabled;
    private Long createdAt;
    private Long updatedAt;
}
