package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Every provider notification as received, kept 30 days (support, and ignoring repeats). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_provider_events")
public class CcProviderEvent {
    /** The provider event id, or callId|status|at when there is none: unique, so repeats are dropped. */
    @Id
    private String providerEventId;
    private String provider;
    private String kind;
    private String callId;
    private java.util.Date receivedAt;
    private Map<String, String> params;
    private String result;
}
