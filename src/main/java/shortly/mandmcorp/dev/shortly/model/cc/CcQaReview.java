package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.QaStatus;

/** Quality review of one interaction (spec 2.4, 4.6). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_qa_reviews")
public class CcQaReview {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private String interactionId;
    private String agentId;
    private String agentName;
    private String officeId;
    private String reviewerId;
    private String reviewerName;
    private long at;
    private List<Score> scores;
    private boolean criticalFail;
    private int total;
    private boolean passed;
    private String comments;
    private QaStatus status;
    private String agentComment;
    private String disputeNote;
    private String decisionNote;
    private String decidedByName;
    private Long decidedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Score {
        private String key;
        /** 0–100: how far the item was met. */
        private int score;
        private String note;
    }
}
