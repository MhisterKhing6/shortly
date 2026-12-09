package shortly.mandmcorp.dev.shortly.model.people;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A clearance item waived by an admin, with the reason. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Waiver {
    private String reason;
    private Long at;
    private String byName;
}
