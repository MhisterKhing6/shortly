package shortly.mandmcorp.dev.shortly.model.returns;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** On the parcel: which return it's on and where that return is (RETURNS_BACKEND_SPEC 2.3). */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReturnToSender {
    private String returnId;
    private ReturnEnums.ReturnStatus status;
}
