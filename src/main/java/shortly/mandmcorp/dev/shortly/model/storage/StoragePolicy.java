package shortly.mandmcorp.dev.shortly.model.storage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.FeeMode;

/** A facility's rules (BR-10, BR-12): terms, intake, collection, fees, dates, notifications, privacy. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class StoragePolicy {
    // Terms
    private String termsVersion;
    private String termsText;
    @Builder.Default private List<String> prohibitedItems = new ArrayList<>();
    // Intake
    private boolean sealRequired;
    @Builder.Default private int minPhotos = 1;
    // Collection
    private boolean otpRequired;
    private boolean idCheckRequired;
    private boolean allowRepresentatives;
    private boolean separateIntakeAndRelease;
    private boolean payBeforeRelease;
    /** What the student should bring to collect (shown on the public receipt). */
    private String collectionNote;
    // Fees (GHS)
    @Builder.Default private FeeMode feeMode = FeeMode.NONE;
    private double flatFee;
    @Builder.Default private Map<String, Double> sizeFees = new LinkedHashMap<>();
    private double lateFeePerDay;
    private int graceDays;
    // Dates
    @Builder.Default private int defaultStorageDays = 90;
    @Builder.Default private int abandonedAfterDays = 30;
    // Notifications
    private boolean notifyOnIntake;
    @Builder.Default private int reminderDaysBefore = 3;
    // Privacy
    @Builder.Default private boolean maskContacts = true;
}
