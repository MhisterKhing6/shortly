package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.storage.StorageBooking;
import shortly.mandmcorp.dev.shortly.model.storage.StorageCustomer;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;

/**
 * Reminder and overdue SMS (section 5), once a day per facility at 09:00 in the facility's timezone.
 * Checked hourly; a run is recorded in storage_job_runs (one per facility and day) so it never repeats.
 */
@Component
@Slf4j
public class StorageJobs {

    public static final int SEND_HOUR = 9;

    private final StorageCore core;

    public StorageJobs(StorageCore core) {
        this.core = core;
    }

    @Scheduled(cron = "${shortly.storage.reminder-cron:0 5 * * * *}")
    public void hourly() {
        for (StorageFacility f : core.mongo().find(new Query(Criteria.where("active").is(true)), StorageFacility.class)) {
            try {
                ZoneId zone = StorageCore.zone(f);
                ZonedDateTime now = ZonedDateTime.now(zone);
                if (now.getHour() < SEND_HOUR) continue;
                if (!claimDay(f.getId(), now.toLocalDate())) continue;
                remind(f, now.toLocalDate());
            } catch (RuntimeException e) {
                log.warn("Storage reminders for facility {} failed: {}", f.getId(), e.getMessage());
            }
        }
    }

    /** True the first time this facility's job runs on this local day. */
    private boolean claimDay(String facilityId, LocalDate day) {
        try {
            core.mongo().insert(new org.bson.Document("_id", facilityId + "_" + day).append("at", System.currentTimeMillis()), "storage_job_runs");
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    void remind(StorageFacility f, LocalDate today) {
        StoragePolicy p = StorageCore.policy(f);
        ZoneId zone = StorageCore.zone(f);
        List<StorageBooking> open = core.mongo().find(new Query(Criteria.where("facilityId").is(f.getId())
                .and("status").in(BookingStatus.ACTIVE, BookingStatus.PART_RELEASED).and("heldCount").gt(0)), StorageBooking.class);
        for (StorageBooking b : open) {
            if (b.getDueAt() == null) continue;
            String text = message(f, p, b, ChronoUnit.DAYS.between(today, StorageRules.localDate(b.getDueAt(), zone)));
            if (text == null) continue;
            StorageCustomer cu = core.mongo().findById(b.getCustomerId(), StorageCustomer.class);
            if (cu != null) core.sms(cu.getPhone(), text);
        }
    }

    /** The SMS for a booking due in daysToDue days (negative = overdue), or null for none today. */
    static String message(StorageFacility f, StoragePolicy p, StorageBooking b, long daysToDue) {
        int n = b.getHeldCount();
        String items = n + (n == 1 ? " item" : " items");
        if (daysToDue == p.getReminderDaysBefore() || daysToDue == 0) {
            return "Reminder: collect your " + items + " (" + b.getRef() + ") by " + StorageSms.date(b.getDueAt(), f) + " at " + f.getName() + ".";
        }
        long late = -daysToDue;
        if (late >= 1 && (late == 1 || (late - 1) % 7 == 0)) {
            String fee = p.getLateFeePerDay() > 0
                    ? " Late fees of GHS " + String.format("%.2f", p.getLateFeePerDay()) + " per item per day apply from "
                            + StorageSms.date(b.getDueAt() + (p.getGraceDays() + 1L) * StorageRules.DAY_MS, f) + "."
                    : "";
            return "Your items (" + b.getRef() + ") at " + f.getName() + " are overdue." + fee;
        }
        return null;
    }
}
