package shortly.mandmcorp.dev.shortly.model.storage;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PaymentMethod;

/** A payment, waiver or refund on a booking (refunds count negative in paid). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "storage_payments")
public class StoragePayment {
    @Id private String id;
    private String companyId;
    private String facilityId;
    private String bookingId;
    private double amount;
    private PaymentMethod method;
    private String reference;
    private String note;
    private String overrideId;
    private long at;
    private String byId;
    private String byName;
}
