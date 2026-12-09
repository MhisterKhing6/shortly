package shortly.mandmcorp.dev.shortly.dto.request;

import java.util.List;
import java.util.Map;

import lombok.Data;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.KpiPlan;
import shortly.mandmcorp.dev.shortly.model.people.Review;

/** Request bodies of the People & HR endpoints (SOP Vol. 9). Who and when always come from the token. */
public final class PeopleRequests {
    private PeopleRequests() {}

    @Data public static class EmployeeInput {
        private String name, phoneNumber, email, role, jobTitle, officeId, employmentType, startDate, endDate,
                supervisorId, shiftStart, emergencyContact, objectives;
        private Double monthlySalary, allowances;
        private Boolean createAccess;
        /** Rejected: these change through their own endpoints. */
        private Object endAssessment, status;
    }
    @Data public static class SalaryBody { private Double monthlySalary, allowances; private String effectiveOn, reason; }
    @Data public static class StatusBody { private String status, reason; }
    @Data public static class OnboardingBody { private String key; private Boolean done; }
    @Data public static class DocumentBody { private String type, url, number, expiresOn; }
    @Data public static class EndAssessmentBody { private String outcome, objectivesMet, note; }
    @Data public static class StepBody { private String step, gaps, trainerName; private Long at; private Integer score; }
    @Data public static class ReasonBody { private String reason, note; }
    @Data public static class SessionBody { private String title, competency, date, trainerName, officeId; private List<String> employeeIds; }
    @Data public static class SessionAttendanceBody { private List<String> attended; private Boolean demonstrated; }
    @Data public static class CheckInBody { private String key, notes; private Map<String, String> ratings; }
    @Data public static class ProbationDecisionBody { private String decision, note, extendedTo; }
    @Data public static class TargetsBody { private String phase1Targets, phase2Targets; }
    @Data public static class AttendanceFix { private String status, reason; private Long clockInAt, clockOutAt; }
    @Data public static class ReportBody { private String date, kind, reason, expectedAt; }
    @Data public static class LeaveBody {
        private String employeeId, type, from, to, reason, coverEmployeeId, handoverNote, attachmentUrl;
        private Boolean retroactive;
    }
    @Data public static class DecisionBody { private Boolean approve; private String note; }
    @Data public static class ReviewStart { private String employeeId, period, noPlanReason; }
    @Data public static class ReviewUpdate {
        private List<Review.Score> scores;
        private String strengths, gaps, actions, status;
        private Boolean integrityFlag;
    }
    @Data public static class CommentBody { private String comment; }
    @Data public static class RecognitionBody { private String employeeId, reviewId, title, reason; private Double amount; }
    @Data public static class KpiBody { private String employeeId, period, note; private List<KpiPlan.Target> targets; }
    @Data public static class AckBody { private String note; }
    @Data public static class CaseBody {
        private String kind, employeeId, summary, standard, support, allegation, facts, interimAction, category;
        private Boolean confidential;
        private List<HrCase.Checkpoint> checkpoints;
    }
    @Data public static class ConcernBody { private String category, summary; private Boolean confidential; }
    @Data public static class NoteBody { private String kind, text, url; }
    @Data public static class ResponseBody { private String response; }
    @Data public static class CheckpointResult { private String result, note; }
    @Data public static class CaseDecision {
        private String decision, outcome, responseWaived, pipOutcome;
        private Integer appealDays;
        private HrCase.Checkpoint newCheckpoint;
    }
    @Data public static class CaseStatus { private String status, note; }
    @Data public static class MoveBody {
        private String employeeId, kind, toOfficeId, toRole, newJobTitle, effectiveOn, endsOn, reason;
        private Double newSalary;
    }
    @Data public static class HandoverBody { private String handoverNote; }
    @Data public static class ClearanceBody { private String key, waiveReason; private Boolean done; }
    @Data public static class ExitBody { private String employeeId, type, noticeOn, finalDay, reason, documentUrl; }
    @Data public static class ExitUpdate { private Double finalPayAmount; private String exitInterviewNote, finalDay; }
    @Data public static class CriticalRoleBody { private String officeId, title, holderId, backupId, criticalTasks; }
    @Data public static class BackupTestBody { private String result, note, movementId; private Long at; }
    @Data public static class WatchReview { private String status, note; }
    @Data public static class PayAdjustmentBody { private String employeeId, month, kind, reason, evidenceUrl; private Double amount, hours; }
    @Data public static class OrientationBody { private String note; }
}
