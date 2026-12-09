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
@Document(collection = "people_recognitions")
public class Recognition {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String officeId;
    private String reviewId;
    private String title;
    private String reason;
    private Double amount;
    private String month;
    private Long at;
    private String byName;
    @org.springframework.data.annotation.Transient private List<String> laterIssues;
}
