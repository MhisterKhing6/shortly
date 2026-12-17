package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentMode;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.HangupBy;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.OfferResult;

/** A call through the phone provider (telephony spec 8.1). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_calls")
public class CcCall {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private String provider;
    private String providerCallId;
    @Builder.Default
    private List<String> providerLegIds = new ArrayList<>();
    private Direction direction;
    private CallStatus status;
    private String officeId;
    private String officeName;
    private String lineId;
    private String lineLabel;
    private String fromNumber;
    private String toNumber;
    private String customerPhone;
    private String agentId;
    private String agentName;
    private AgentMode agentMode;
    private String taskId;
    private String taskKind;
    private String ticketId;
    private String ticketRef;
    private String parcelId;
    private String customerName;
    private String reason;
    private Long createdAt;
    private Long queuedAt;
    private Long ringingAt;
    private Long answeredAt;
    private Long endedAt;
    private Integer waitSeconds;
    private Integer talkSeconds;
    @Builder.Default
    private int holdSeconds = 0;
    private Integer wrapUpSeconds;
    private HangupBy hangupBy;
    private String endReason;
    @Builder.Default
    private List<Offer> offers = new ArrayList<>();
    private String offeredTo;
    private Long offerExpiresAt;
    private boolean onHold;
    @JsonIgnore
    private Long holdStartedAt;
    /** null = not asked (recording follows the settings); false = the customer opted out. */
    private Boolean recordingConsent;
    @JsonIgnore
    private String recordingKey;
    @JsonIgnore
    private String voicemailKey;
    private boolean recordingAvailable;
    private boolean hasVoicemail;
    private Double cost;
    private String currency;
    private String interactionId;
    /** CALLBACK task made for this call (missed, after hours, waited too long). */
    private String callbackTaskId;
    private Long updatedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Offer {
        private String agentId;
        private long at;
        private OfferResult result;
    }
}
