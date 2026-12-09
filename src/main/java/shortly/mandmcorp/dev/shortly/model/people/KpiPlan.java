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
@Document(collection = "people_kpi_plans")
public class KpiPlan {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String officeId;
    private String role;
    private String period;
    private Integer scorecardVersion;
    private List<Target> targets;
    private String note;
    private Long agreedAt;
    private String agreedByName;
    private Long acknowledgedAt;
    private String employeeNote;

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class Target { private String key; private String target; }
}
