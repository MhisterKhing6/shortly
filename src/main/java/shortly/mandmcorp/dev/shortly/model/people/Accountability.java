package shortly.mandmcorp.dev.shortly.model.people;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** What a person still holds, from ParcelFlow's own records. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Accountability {
    private int openParcels;
    private double cashOutstanding;
    private boolean vehicleOut;
    private int keysOut;
    private int openFuelAdvances;
}
