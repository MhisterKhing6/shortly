package shortly.mandmcorp.dev.shortly.dto.response;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result of a bulk SMS send. {@code accepted} is true only when MNotify answered with
 * status "success"; the provider* fields carry MNotify's own answer so the caller can show it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BulkSmsResponse {
    private boolean accepted;

    /** Numbers (normalised to +233…) actually handed to MNotify. */
    private List<String> recipients;
    /** Inputs that could not be turned into a valid international number; not sent. */
    private List<String> invalidNumbers;
    /** How many repeated numbers were dropped after normalising. */
    private int duplicatesRemoved;

    private String providerStatus;
    private String providerCode;
    private String providerMessage;
    private Integer totalSent;
    private Integer totalRejected;
    private List<String> numbersSent;
    private Number creditUsed;
    private Number creditLeft;
}
