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
@Document(collection = "people_reviews")
public class Review {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String role;
    private String officeId;
    private String period;
    private Integer scorecardVersion;
    private List<Score> scores;
    private String strengths;
    private String gaps;
    private String actions;
    private String employeeComment;
    private Boolean integrityFlag;
    private String status;
    private String reviewerName;
    private Long createdAt;
    private Long discussedAt;
    private Long finalisedAt;
    private String kpiPlanId;
    private String noPlanReason;
    @org.springframework.data.annotation.Transient private Double total;

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Score { private String key; private Double score; private String evidence; private Double suggested; }
}
