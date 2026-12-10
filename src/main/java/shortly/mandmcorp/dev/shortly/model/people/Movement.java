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
@Document(collection = "people_movements")
public class Movement {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String kind;
    private String fromOfficeId;
    private String fromOfficeName;
    private String toOfficeId;
    private String toOfficeName;
    private String fromRole;
    private String toRole;
    private String newJobTitle;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String effectiveOn;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String endsOn;
    private String reason;
    private Double newSalary;
    private String status;
    private String proposedByName;
    private Long proposedAt;
    private String approvedByName;
    private Long approvedAt;
    private String decisionNote;
    private String handoverNote;
    private Accountability accountability;
    @Builder.Default private Map<String, Employee.Stamp> clearance = new LinkedHashMap<>();
    @Builder.Default private Map<String, Waiver> waived = new LinkedHashMap<>();
    private Long completedAt;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String reviewOn;
    private Orientation orientation;
    @JsonIgnore private Boolean orientationReminded;
    @JsonIgnore private Boolean actingEndReminded;

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class Orientation { private Long at; private String byName; private String note; }
}
