package shortly.mandmcorp.dev.shortly.model.cc;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;

/** One piece of work in the queue (spec 2.1). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_tasks")
public class CcTask {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private TaskKind kind;
    private TaskStatus status;
    private String parcelId;
    private String ticketId;
    private String customerName;
    /** 0XXXXXXXXX */
    private String phone;
    private String altPhone;
    private String officeId;
    private String officeName;
    private String reason;
    private Long createdAt;
    private Long dueAt;
    private Long notBefore;
    private int attempts;
    private Long lastAttemptAt;
    private String lastDisposition;
    private String claimedById;
    private String claimedByName;
    private Long claimedAt;
    private Double codAmount;
    private TicketPriority ticketPriority;
    private Long doneAt;
    private String doneByName;
    /** Telephony: the missed incoming call a CALLBACK came from, and whether it left a voicemail. */
    private String callId;
    private boolean hasVoicemail;
    /** What created it ("FAILED_DELIVERY:<assignment>:<parcel>"), so the same event never makes two tasks. */
    @JsonIgnore
    private String sourceKey;

    // ---- QueueItem fields, computed when read ----
    @Transient
    private Priority priority;
    @Transient
    private Boolean workable;
    @Transient
    private String waitReason;

    public record Priority(int score, java.util.List<String> reasons) {}
}
