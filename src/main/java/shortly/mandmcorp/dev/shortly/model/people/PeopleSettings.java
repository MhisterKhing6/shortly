package shortly.mandmcorp.dev.shortly.model.people;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** HR rules, one document per company (id = companyId or "default"). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_settings")
public class PeopleSettings {
    @Id @JsonIgnore private String id;
    @Builder.Default private String trainingPolicy = "BLOCK";
    @Builder.Default private Integer trainingPassMark = 80;
    @Builder.Default private Integer refresherMonths = 12;
    @Builder.Default private Integer probationMonths = 3;
    @Builder.Default private Integer lateGraceMinutes = 10;
    @Builder.Default private String defaultShiftStart = "07:30";
    @Builder.Default private Boolean workSaturday = true;
    @Builder.Default private Integer annualLeaveDays = 15;
    @Builder.Default private Integer maxCarryOverDays = 5;
    @Builder.Default private Integer leaveNoticeDays = 7;
    @Builder.Default private Integer recognitionMinScore = 85;
    @Builder.Default private List<String> publicHolidays = new ArrayList<>(List.of("2026-12-25", "2026-12-26", "2027-01-01"));
    @Builder.Default private List<Scorecard> scorecards = new ArrayList<>();
    @Builder.Default private Integer absenceAlertCount = 3;
    @Builder.Default private Integer lateAlertCount = 4;
    @Builder.Default private Integer recordRetentionYears = 6;
    /** Earlier scorecard versions, kept so old reviews can show the card they were scored with. */
    @Builder.Default private List<Scorecard> scorecardHistory = new ArrayList<>();
    /** False until an admin saves the rules: the training gate only applies once HR rules are adopted. */
    @JsonIgnore private boolean saved;
    @JsonIgnore private Long updatedAt;
    @JsonIgnore private String updatedByName;

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class Scorecard {
        private String role;
        private Integer version;
        private Long approvedAt;
        private Boolean proposed;
        private List<Dimension> dimensions;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class Dimension {
        private String key;
        private String label;
        private Double weight;
        private String source;
    }
}
