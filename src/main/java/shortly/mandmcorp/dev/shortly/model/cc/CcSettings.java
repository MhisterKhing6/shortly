package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.List;
import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** One record per company (id = companyId). Defaults: CcRules.defaultSettings(). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_settings")
public class CcSettings {
    @Id
    @JsonIgnore
    private String companyId;

    private Hours callingHours;
    private List<Integer> retryMinutes;
    private boolean smsOnFirstMiss;
    private int claimMinutes;
    private int storageReminderDays;
    private int followUpSharePct;
    /** Per priority (URGENT, HIGH, NORMAL, LOW). */
    private Map<String, Sla> sla;
    private boolean csatEnabled;
    private int qaPerAgentWeekly;
    private String recordingNotice;
    /** Agents may work every station's queue (the sample backend's behaviour). */
    @Builder.Default
    private boolean agentsAllStations = true;

    // ---- Telephony (telephony spec 8.2) ----
    private boolean telephonyEnabled;
    private String provider;
    private int ringTimeoutSeconds;
    private int offerSeconds;
    private int maxWaitSeconds;
    private int wrapUpSeconds;
    private boolean inboundAnyStation;
    private boolean menuEnabled;
    private boolean recordingEnabled;
    private int recordingRetentionDays;
    private boolean allowInternational;
    /** GHS per company per day; null = no cap. */
    private Double dailySpendCap;
    /** When recording was switched on: date and the legal adviser (telephony spec 7). */
    private String recordingNote;

    private Long updatedAt;
    private String updatedByName;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Hours {
        /** "08:00" */
        private String start;
        /** "19:00" */
        private String end;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Sla {
        private int firstResponseMinutes;
        private int resolveHours;
    }
}
