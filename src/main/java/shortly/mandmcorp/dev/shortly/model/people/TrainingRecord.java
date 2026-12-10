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
@Document(collection = "people_training")
public class TrainingRecord {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String competency;
    private Long explainedAt;
    private Long demonstratedAt;
    private Long supervisedPracticeAt;
    private Long assessedAt;
    private Integer assessmentScore;
    private Boolean assessmentPassed;
    private String gaps;
    private Long authorizedAt;
    private String authorizedByName;
    private String trainerName;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String refresherDueOn;
    /** Failed assessments (training-needs analysis), and whether the first attempt passed. */
    @Builder.Default private List<Long> failedAt = new ArrayList<>();
    private Boolean firstAttemptPassed;
    @org.springframework.data.annotation.Transient private String state;
}
