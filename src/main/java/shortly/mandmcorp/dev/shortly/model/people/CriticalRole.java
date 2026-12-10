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
@Document(collection = "people_critical_roles")
public class CriticalRole {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String officeId;
    private String title;
    private String holderId;
    private String holderRole;
    private String backupId;
    private String readiness;
    private String criticalTasks;
    private Long lastReviewedAt;
    private String lastReviewedByName;
    private Long lastTestedAt;
    private Test lastTest;
    @JsonIgnore private Long testReminderAt;
    @org.springframework.data.annotation.Transient private String holderName;
    @org.springframework.data.annotation.Transient private String backupName;
    @org.springframework.data.annotation.Transient private String officeName;

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Test { private String result; private String note; private String byName; private String movementId; private Long at; }
}
