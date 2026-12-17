package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.EscalatedTo;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.SlaState;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketCategory;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketChannel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;

/** A complaint (spec 2.3). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_tickets")
public class CcTicket {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private String ref;
    private TicketCategory category;
    private TicketPriority priority;
    private TicketStatus status;
    private String summary;
    private String parcelId;
    private String customerName;
    private String phone;
    private TicketChannel channel;
    private String officeId;
    private String officeName;
    private String assignedToId;
    private String assignedToName;
    private Long openedAt;
    private String openedById;
    private String openedByName;
    private Long firstResponseDueAt;
    private Long firstResponseAt;
    private Long resolveDueAt;
    private EscalatedTo escalatedTo;
    private String escalationReason;
    private Long resolvedAt;
    private Long closedAt;
    private String resolutionCode;
    private String resolutionNote;
    private Double compensationAmount;
    private String compensationApprovedByName;
    private int reopenedCount;
    private Csat csat;
    /** When the CSAT SMS went out (matching replies within 7 days). */
    private Long csatSentAt;
    @Builder.Default
    private List<Note> notes = new ArrayList<>();
    private Long updatedAt;
    /** Notifications already sent by the deadline job: AT_RISK, BREACHED, FIRST_RESPONSE. */
    @JsonIgnore
    @Builder.Default
    private List<String> alertsSent = new ArrayList<>();

    @Transient
    private SlaState slaState;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Note {
        private long at;
        private String byName;
        private String text;
        private boolean internal;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Csat {
        private int score;
        private String comment;
        private long at;
    }
}
