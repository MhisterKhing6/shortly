package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** One of a station's phone numbers (telephony spec 8.2). */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_phone_lines")
public class CcPhoneLine {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private String officeId;
    private String officeName;
    /** +233XXXXXXXXX */
    private String number;
    private String label;
    private String provider;
    private boolean inboundEnabled;
    private boolean outboundEnabled;
    @com.fasterxml.jackson.annotation.JsonProperty("isDefault")
    private boolean isDefault;
    /** Per weekday (MONDAY..SUNDAY) → {start, end}; missing day = closed; null map = company calling hours. */
    private Map<String, CcSettings.Hours> hours;
    private String closedMessage;
    private boolean menuEnabled;
    private Long updatedAt;
}
