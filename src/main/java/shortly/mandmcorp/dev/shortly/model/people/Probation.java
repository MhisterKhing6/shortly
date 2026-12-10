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
@Document(collection = "people_probations")
public class Probation {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String officeId;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String startOn;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String endOn;
    @Builder.Default private List<CheckIn> checkIns = new ArrayList<>();
    private String decision;
    private String decisionNote;
    private Long decidedAt;
    private String decidedByName;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String extendedTo;
    private String phase1Targets;
    private String phase2Targets;
    private Long targetsUpdatedAt;
    private String targetsByName;

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class CheckIn { private String key; private Long at; private Map<String, String> ratings; private String notes; private String byName; }
}
