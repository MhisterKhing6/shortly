package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;

/** Dates as students read them in SMS ("Fri 20 Jan"), in the facility's timezone. */
final class StorageSms {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.UK);

    private StorageSms() {}

    static String date(long epochMs, StorageFacility f) {
        return Instant.ofEpochMilli(epochMs).atZone(StorageCore.zone(f)).format(DAY);
    }

    static String time(long epochMs, StorageFacility f) {
        return Instant.ofEpochMilli(epochMs).atZone(StorageCore.zone(f)).format(TIME);
    }
}
