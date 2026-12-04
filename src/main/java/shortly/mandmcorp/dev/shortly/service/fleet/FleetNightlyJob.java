package shortly.mandmcorp.dev.shortly.service.fleet;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetDocument;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.OwnerType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;
import shortly.mandmcorp.dev.shortly.utils.BusinessDay;

/**
 * Part C nightly job (00:30 Africa/Accra):
 * 1. ACTIVE vehicles with expired or missing required documents go OUT_OF_SERVICE.
 * 2. Expiry reminders at expiryReminderDays, 7 and 1 day before and on the day: SMS to the branch
 *    manager, and to the rider (push, else SMS) for their driving licence.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class FleetNightlyJob {

    static final String SYSTEM = "System";

    private final MongoTemplate mongo;
    private final FleetCore core;
    private final FleetSettingsService settings;
    private final FleetNotifier notifier;
    private final UserRepository userRepository;

    @Scheduled(cron = "${shortly.fleet.nightly-cron:0 30 0 * * *}", zone = "Africa/Accra")
    public void run() {
        try {
            int off = blockVehicles();
            int reminders = sendReminders();
            log.info("Fleet nightly job: {} vehicle(s) taken off the road, {} expiry reminder(s) sent", off, reminders);
        } catch (RuntimeException e) {
            log.error("Fleet nightly job failed", e);
        }
    }

    int blockVehicles() {
        List<Vehicle> active = mongo.find(new Query(Criteria.where("status").is(VehicleStatus.ACTIVE)), Vehicle.class);
        Map<String, List<DocType>> blocking = core.docsBlocking(active);
        int count = 0;
        for (Vehicle v : active) {
            List<DocType> b = blocking.getOrDefault(v.getId(), List.of());
            if (b.isEmpty()) continue;
            core.setStatus(v, VehicleStatus.OUT_OF_SERVICE, "Documents expired or missing", null, SYSTEM);
            notifier.smsManagers(v.getOfficeId(), "Vehicle " + v.getAssetId() + " is off the road: documents expired or missing ("
                    + String.join(", ", b.stream().map(FleetRules::label).toList()) + ").");
            count++;
        }
        return count;
    }

    int sendReminders() {
        LocalDate today = BusinessDay.today();
        Map<String, FleetSettings> settingsByCompany = new HashMap<>();
        List<FleetDocument> docs = mongo.find(new Query(Criteria.where("replacedById").is(null).and("expiresOn").ne(null)
                .gte(BusinessDay.startMs(today)).lt(BusinessDay.endMs(today.plusDays(400)))), FleetDocument.class);
        int count = 0;
        for (FleetDocument d : docs) {
            FleetSettings s = settingsByCompany.computeIfAbsent(String.valueOf(d.getCompanyId()), k -> settings.forCompany(d.getCompanyId()));
            long days = java.time.temporal.ChronoUnit.DAYS.between(today, BusinessDay.of(d.getExpiresOn()));
            if (!Set.of((long) s.getExpiryReminderDays(), 7L, 1L, 0L).contains(days)) continue;
            String when = days == 0 ? "today" : "in " + days + (days == 1 ? " day" : " days");
            String what = FleetRules.label(d.getDocType());
            notifier.smsManagers(d.getOfficeId(), "Reminder: the " + what + " of " + d.getOwnerName() + " expires " + when
                    + " (" + BusinessDay.of(d.getExpiresOn()) + "). Renew it in the fleet screen.");
            if (d.getOwnerType() == OwnerType.RIDER && d.getDocType() == DocType.DRIVING_LICENCE) {
                User rider = userRepository.findById(d.getOwnerId()).orElse(null);
                notifier.rider(rider, "Your driving licence expires " + when, "Renew it and show the new one to your manager.",
                        "/rider/vehicle", rider == null ? null : "Hello " + rider.getName() + ", your driving licence expires " + when
                                + ". Please renew it and show it to your manager.");
            }
            count++;
        }
        return count;
    }
}
