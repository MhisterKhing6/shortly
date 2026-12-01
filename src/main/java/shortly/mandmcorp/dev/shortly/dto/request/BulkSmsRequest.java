package shortly.mandmcorp.dev.shortly.dto.request;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** Body of POST /api-call-center/sms — one message sent to every number in the list (no OTP). */
@Data
public class BulkSmsRequest {

    @NotBlank(message = "Message is required")
    @Size(max = 918, message = "Message must be at most 918 characters (6 SMS pages)")
    private String message;

    @NotEmpty(message = "At least one phone number is required")
    @Size(max = 1000, message = "At most 1000 phone numbers per request")
    private List<String> phoneNumbers;
}
