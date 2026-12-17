package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;

/** Every call and message (spec 2.2). Append-only. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_interactions")
public class CcInteraction {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private Direction direction;
    private Channel channel;
    private String taskId;
    private String taskKind;
    private String ticketId;
    private String parcelId;
    private String phone;
    private String customerName;
    private String officeId;
    private String agentId;
    private String agentName;
    private Long startedAt;
    private Long endedAt;
    private String disposition;
    private Map<String, Object> fields;
    private String notes;
    private String messageBody;
    private String templateId;
    private boolean reached;
    /** Whether a QA review exists for it. */
    private boolean reviewed;

    // ---- Telephony (6.5) ----
    private String callId;
    private Boolean answered;
    private Integer talkSeconds;
    private boolean recordingAvailable;
    private Boolean recordingConsent;
    private boolean outcomeMismatch;
}
