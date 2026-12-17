package shortly.mandmcorp.dev.shortly.model.cc;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentMode;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;

/** Live state of a call-centre agent (id = userId). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_agents")
public class CcAgent {
    @Id
    private String agentId;
    @JsonIgnore
    private String companyId;
    private String name;
    private String officeId;
    private AgentStatus status;
    private long since;
    private String currentTaskId;

    // ---- Telephony ----
    private Device device;
    private String currentCallId;
    private int missedOffersInRow;
    private String statusNote;
    /** The call ringing for this agent now (one offer at a time). */
    @JsonIgnore
    private String offeredCallId;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Device {
        private AgentMode mode;
        private String phone;
    }
}
