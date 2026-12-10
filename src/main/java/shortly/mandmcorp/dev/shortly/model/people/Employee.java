package shortly.mandmcorp.dev.shortly.model.people;

import java.util.*;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A staff member (SOP Vol. 9). Linked to the ParcelFlow login by userId. Dates are yyyy-mm-dd (Africa/Accra). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_employees")
public class Employee {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String userId;
    private String staffNo;
    private String name;
    private String phoneNumber;
    private String email;
    private String role;
    private String jobTitle;
    private String officeId;
    private String officeName;
    private String employmentType;
    private String status;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String startDate;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String endDate;
    private String supervisorId;
    private String supervisorName;
    private String shiftStart;
    private String emergencyContact;
    private Double monthlySalary;
    private Double allowances;
    @Builder.Default private Map<String, Stamp> onboarding = new LinkedHashMap<>();
    private boolean accessActive;
    private String objectives;
    private EndAssessment endAssessment;
    /** Status before ON_LEAVE/SUSPENDED etc., restored when it ends. */
    @JsonIgnore private String previousStatus;
    private Long createdAt;
    private Long updatedAt;

    // ---- computed for lists (not stored) ----
    @org.springframework.data.annotation.Transient private Integer fileHave;
    @org.springframework.data.annotation.Transient private Integer fileRequired;
    @org.springframework.data.annotation.Transient private List<String> untrainedControlled;
    @org.springframework.data.annotation.Transient @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String probationEndOn;
    @org.springframework.data.annotation.Transient @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String nextCheckInOn;
    @org.springframework.data.annotation.Transient private Integer openCases;

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class Stamp { private Long at; private String byName; }

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class EndAssessment { private String outcome; private String objectivesMet; private String note; private Long at; private String byName; }
}
