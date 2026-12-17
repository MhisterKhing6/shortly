package shortly.mandmcorp.dev.shortly.model.cc;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;

/** History of agent status changes, for time-on-break reports. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_agent_status_log")
public class CcAgentStatusLog {
    @Id
    private String id;
    private String companyId;
    private String agentId;
    private String officeId;
    private AgentStatus from;
    private AgentStatus to;
    private long at;
    private String note;
    private String byName;
}
