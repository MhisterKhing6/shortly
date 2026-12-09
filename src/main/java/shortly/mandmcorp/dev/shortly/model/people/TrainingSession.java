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
@Document(collection = "people_training_sessions")
public class TrainingSession {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String title;
    private String competency;
    private String date;
    private String trainerName;
    private String officeId;
    private List<String> employeeIds;
    private List<String> attended;
    private Boolean demonstrated;
    private Long createdAt;
    private String createdByName;
}
