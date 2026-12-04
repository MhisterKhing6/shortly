package shortly.mandmcorp.dev.shortly.dto.request;

import lombok.Data;
import shortly.mandmcorp.dev.shortly.enums.FuelRequestStatus;

@Data
public class FuelRequestUpdateDto {
    private String station;
    private String fuelStationNumber;
    private String attendantNumber;
    private String notes;
    private String tank;
    private Double amount;
    private FuelRequestStatus status;

    /** Fleet: vehicle being fuelled (optional until the rider app always sends it). */
    private String vehicleId;
    private Double odometerKm;
    private Double litres;
    private String receiptUrl;
}
