package shortly.mandmcorp.dev.shortly.model.cc;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Access log for personal data: customer lookups (Act 843) and recording plays. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_access_log")
public class CcLog {
    @Id
    private String id;
    private String companyId;
    /** CUSTOMER_VIEW, RECORDING_PLAY, VOICEMAIL_PLAY */
    private String action;
    private String subject;
    private String userId;
    private String userName;
    private long at;
}
