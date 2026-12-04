package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;

/** Part B: fleet rules, one record per company; defaults until saved. */
@Service
@RequiredArgsConstructor
public class FleetSettingsService {

    private final MongoTemplate mongoTemplate;
    private final FleetAccess access;

    public static String key(String companyId) {
        return companyId == null ? "default" : companyId;
    }

    /** Settings of a company (no access check; internal use). */
    public FleetSettings forCompany(String companyId) {
        FleetSettings s = mongoTemplate.findById(key(companyId), FleetSettings.class);
        return s != null ? s : FleetSettings.defaults(key(companyId));
    }

    public FleetSettings get() {
        return forCompany(access.caller().companyId());
    }

    public FleetSettings save(FleetSettings body) {
        FleetAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only an admin can change the fleet rules.");
        if (body == null) throw FleetAccess.bad("inspectionPolicy", "Send the fleet rules.");
        Map<String, String> errors = new LinkedHashMap<>();
        if (body.getInspectionPolicy() == null) errors.put("inspectionPolicy", "Choose BLOCK or WARN.");
        if (body.getRepairApprovalLimit() == null || body.getRepairApprovalLimit() < 0) errors.put("repairApprovalLimit", "Enter 0 or more.");
        if (body.getExpiryReminderDays() == null || body.getExpiryReminderDays() < 1) errors.put("expiryReminderDays", "Enter at least 1 day.");
        if (body.getDefaultServiceIntervalKm() == null || body.getDefaultServiceIntervalKm() <= 0) errors.put("defaultServiceIntervalKm", "Enter more than 0 km.");
        if (body.getDefaultServiceIntervalDays() == null || body.getDefaultServiceIntervalDays() <= 0) errors.put("defaultServiceIntervalDays", "Enter more than 0 days.");
        if (!FleetRules.isHHmm(body.getAfterHoursStart())) errors.put("afterHoursStart", "Use HH:mm, for example 20:00.");
        if (!FleetRules.isHHmm(body.getAfterHoursEnd())) errors.put("afterHoursEnd", "Use HH:mm, for example 06:00.");
        if (body.getFuelVarianceThresholdPct() == null || body.getFuelVarianceThresholdPct() < 1 || body.getFuelVarianceThresholdPct() > 100) {
            errors.put("fuelVarianceThresholdPct", "Enter a percentage from 1 to 100.");
        }
        if (!errors.isEmpty()) throw new FieldValidationException(errors);
        body.setId(key(c.companyId()));
        body.setUpdatedAt(System.currentTimeMillis());
        body.setUpdatedByName(c.name());
        return mongoTemplate.save(body);
    }
}
