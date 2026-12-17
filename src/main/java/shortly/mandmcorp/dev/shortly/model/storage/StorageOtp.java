package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The one-time collection code of a booking (stored hashed). One per booking: a new send replaces it. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_otps")
public class StorageOtp {
    /** The booking id. */
    @Id private String id;
    private String companyId;
    private String codeHash;
    private String sentTo;
    private long sentAt;
    private long expiresAt;
    private int wrongTries;
}
