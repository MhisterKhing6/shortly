package shortly.mandmcorp.dev.shortly.model.people;

import java.util.*;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;


@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_leave")
public class LeaveRequest {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String officeId;
    private String type;
    private String from;
    private String to;
    private Integer days;
    private String reason;
    private String coverEmployeeId;
    private String coverName;
    private String handoverNote;
    private String attachmentUrl;
    private String status;
    private Long requestedAt;
    private String requestedByName;
    private String decidedByName;
    private Long decidedAt;
    private String decisionNote;
    private Boolean retroactive;
    private String cancelReason;
}
