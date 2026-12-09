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
@Document(collection = "people_exits")
public class Exit {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String officeId;
    private String type;
    private String noticeOn;
    private String finalDay;
    private String reason;
    private String documentUrl;
    private Accountability accountability;
    @Builder.Default private Map<String, Employee.Stamp> clearance = new LinkedHashMap<>();
    @Builder.Default private Map<String, Waiver> waived = new LinkedHashMap<>();
    private Double finalPayAmount;
    private String exitInterviewNote;
    private Long accessRemovedAt;
    private String status;
    private Long closedAt;
    private String closedByName;
    private Long createdAt;
    private String createdByName;
}
