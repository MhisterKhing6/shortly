package shortly.mandmcorp.dev.shortly.service.fleet;

import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectCategory;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Disposition;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.InspectionStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.ItemResult;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;

/**
 * Pure fleet rules (no database). Mirrors the frontend's src/utils/fleetRules.ts: the inspection
 * checklist (SOP Appendix A), disposition, readiness and the after-hours window. Change both together.
 */
public final class FleetRules {

    private FleetRules() {}

    public static final long DAY_MS = 24L * 60 * 60 * 1000;

    // ---- Inspection checklist (32 items) ----
    public static final Set<String> CRITICAL_ITEMS = Set.of(
            "tyre_front", "tyre_rear", "tread", "wheels", "brake_front", "brake_rear",
            "steering", "throttle", "carrier", "helmet");
    public static final Set<String> NA_ALLOWED_ITEMS = Set.of("clutch", "chain", "waterproof", "rain_gear");
    public static final Set<String> NORMAL_ITEMS = Set.of(
            "visible_damage", "plate", "docs_on_board", "licence_on_person", "branding",
            "headlight", "brake_light", "indicators", "horn", "dashboard", "oil", "engine",
            "suspension", "exhaust", "box", "box_lock", "reflectors", "vest");
    public static final Set<String> ALL_ITEMS;
    static {
        Set<String> all = new LinkedHashSet<>();
        all.addAll(CRITICAL_ITEMS);
        all.addAll(NA_ALLOWED_ITEMS);
        all.addAll(NORMAL_ITEMS);
        ALL_ITEMS = Set.copyOf(all);
    }

    public static final Set<DocType> REQUIRED_VEHICLE_DOCS = EnumSet.of(DocType.INSURANCE, DocType.ROADWORTHY, DocType.REGISTRATION);

    /** Categories where a HIGH defect must be taken off the road. */
    private static final Set<DefectCategory> SAFETY_CATEGORIES = EnumSet.of(
            DefectCategory.BRAKES, DefectCategory.TYRES, DefectCategory.STEERING, DefectCategory.STRUCTURE);

    private static final Pattern HH_MM = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    /** Field errors for an inspection submission; empty when valid. */
    public static Map<String, String> validateInspection(List<Inspection.Item> items, Inspection.Readiness readiness) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (items == null || items.isEmpty()) {
            errors.put("items", "Answer every checklist item.");
        } else {
            Set<String> seen = new LinkedHashSet<>();
            for (Inspection.Item item : items) {
                String key = item == null ? null : item.getKey();
                if (key == null || !ALL_ITEMS.contains(key)) {
                    errors.put("items", "Unknown checklist item: " + key);
                    continue;
                }
                if (!seen.add(key)) {
                    errors.put("items." + key, "Item listed twice.");
                    continue;
                }
                ItemResult r = item.getResult();
                if (r == null) {
                    errors.put("items." + key, "Choose a result.");
                } else if (r == ItemResult.NA && !NA_ALLOWED_ITEMS.contains(key)) {
                    errors.put("items." + key, "This item can't be marked not applicable.");
                } else if ((r == ItemResult.FAIL || r == ItemResult.MONITOR) && isBlank(item.getNote())) {
                    errors.put("items." + key, "Add a note saying what is wrong.");
                } else if (r == ItemResult.FAIL && CRITICAL_ITEMS.contains(key) && isBlank(item.getPhotoUrl())) {
                    errors.put("items." + key, "Add a photo of this critical fault.");
                }
            }
            List<String> missing = ALL_ITEMS.stream().filter(k -> !seen.contains(k)).sorted().toList();
            if (!missing.isEmpty()) {
                errors.put("items", "Answer every checklist item. Missing: " + String.join(", ", missing));
            }
        }
        if (readiness == null) {
            errors.put("readiness", "Confirm the readiness checks.");
        } else {
            if (!Boolean.TRUE.equals(readiness.getPpe())) errors.put("readiness.ppe", "Wear your helmet, vest and other PPE.");
            if (!Boolean.TRUE.equals(readiness.getFit())) errors.put("readiness.fit", "You must be fit to ride.");
            if (!Boolean.TRUE.equals(readiness.getPhone())) errors.put("readiness.phone", "Your phone must be charged and working.");
            if (!Boolean.TRUE.equals(readiness.getBoxSecure())) errors.put("readiness.box_secure", "Secure the delivery box.");
            if (!Boolean.TRUE.equals(readiness.getLoadOk())) errors.put("readiness.load_ok", "Check the load is within limits.");
        }
        return errors;
    }

    /** Any critical FAIL → DO_NOT_DISPATCH; else any FAIL or MONITOR → PASS_WITH_MONITORING; else PASS. */
    public static Disposition disposition(List<Inspection.Item> items) {
        boolean flagged = false;
        for (Inspection.Item item : items) {
            if (item.getResult() == ItemResult.FAIL && CRITICAL_ITEMS.contains(item.getKey())) return Disposition.DO_NOT_DISPATCH;
            if (item.getResult() == ItemResult.FAIL || item.getResult() == ItemResult.MONITOR) flagged = true;
        }
        return flagged ? Disposition.PASS_WITH_MONITORING : Disposition.PASS;
    }

    public static DefectCategory categoryForItem(String key) {
        return switch (key) {
            case "brake_front", "brake_rear" -> DefectCategory.BRAKES;
            case "tyre_front", "tyre_rear", "tread", "wheels" -> DefectCategory.TYRES;
            case "steering" -> DefectCategory.STEERING;
            case "headlight", "brake_light", "indicators", "horn", "dashboard" -> DefectCategory.ELECTRICAL;
            case "oil", "engine" -> DefectCategory.ENGINE;
            case "chain" -> DefectCategory.CHAIN;
            case "suspension" -> DefectCategory.SUSPENSION;
            case "carrier", "box", "box_lock" -> DefectCategory.DELIVERY_BOX;
            default -> DefectCategory.OTHER;
        };
    }

    /** CRITICAL for a critical FAIL, HIGH for another FAIL, LOW for MONITOR. */
    public static Severity severityForItem(String key, ItemResult result) {
        if (result == ItemResult.FAIL) return CRITICAL_ITEMS.contains(key) ? Severity.CRITICAL : Severity.HIGH;
        return Severity.LOW;
    }

    /** A defect that must be REMOVE_FROM_SERVICE: CRITICAL, or HIGH in brakes/tyres/steering/structure. */
    public static boolean mustRemoveFromService(Severity severity, DefectCategory category) {
        return severity == Severity.CRITICAL || (severity == Severity.HIGH && SAFETY_CATEGORIES.contains(category));
    }

    // ---- Documents ----
    public enum DocState { VALID, EXPIRING, EXPIRED, MISSING }

    public static DocState docState(boolean present, Long expiresOn, long now, int reminderDays) {
        if (!present) return DocState.MISSING;
        if (expiresOn == null) return DocState.VALID;
        if (expiresOn < now) return DocState.EXPIRED;
        if (expiresOn <= now + reminderDays * DAY_MS) return DocState.EXPIRING;
        return DocState.VALID;
    }

    /** Required vehicle documents that are expired or missing. {@code expiryByType} holds current docs only. */
    public static List<DocType> docsBlocking(Map<DocType, Long> expiryByType, Set<DocType> presentTypes, long now) {
        List<DocType> out = new ArrayList<>();
        for (DocType t : List.of(DocType.INSURANCE, DocType.ROADWORTHY, DocType.REGISTRATION)) {
            if (!presentTypes.contains(t)) { out.add(t); continue; }
            Long exp = expiryByType.get(t);
            if (exp != null && exp < now) out.add(t);
        }
        return out;
    }

    // ---- Time ----
    public static boolean isHHmm(String s) {
        return s != null && HH_MM.matcher(s).matches();
    }

    /** True when {@code now} falls in [start, end); the window may run past midnight. Equal start/end = no window. */
    public static boolean inWindow(LocalTime now, String start, String end) {
        LocalTime s, e;
        try {
            s = LocalTime.parse(start);
            e = LocalTime.parse(end);
        } catch (DateTimeParseException | NullPointerException ex) {
            return false;
        }
        if (s.equals(e)) return false;
        if (s.isBefore(e)) return !now.isBefore(s) && now.isBefore(e);
        return !now.isBefore(s) || now.isBefore(e);
    }

    // ---- Readiness ----
    /** Inputs for one rider's readiness. Null fields mean "none on record". */
    public record ReadinessInput(
            String vehicleId,
            VehicleStatus vehicleStatus,
            InspectionStatus inspectionStatus,
            Disposition inspectionDisposition,
            boolean checkedOutToRider,
            boolean licenceOnFile,
            Long licenceExpiresOn,
            List<DocType> vehicleDocsBlocking,
            long now,
            int expiryReminderDays,
            boolean ignoreCheckout) {}

    public record Readiness(boolean ready, List<String> blockers, List<String> warnings) {}

    /** Same rule as evaluateReadiness in fleetRules.ts: the five conditions; monitoring and licence-expiring are warnings. */
    public static Readiness evaluate(ReadinessInput in) {
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (in.vehicleId() == null) {
            blockers.add("no vehicle");
        } else if (in.vehicleStatus() != VehicleStatus.ACTIVE && in.vehicleStatus() != VehicleStatus.RESTRICTED) {
            blockers.add("vehicle is " + label(in.vehicleStatus()));
        }
        if (in.inspectionStatus() == null) {
            blockers.add("no daily inspection today");
        } else if (in.inspectionDisposition() == Disposition.DO_NOT_DISPATCH) {
            blockers.add("today's inspection failed (do not dispatch)");
        } else if (in.inspectionStatus() == InspectionStatus.REJECTED) {
            blockers.add("today's inspection was rejected");
        } else if (in.inspectionStatus() != InspectionStatus.VERIFIED) {
            blockers.add("today's inspection isn't verified yet");
        } else if (in.inspectionDisposition() == Disposition.PASS_WITH_MONITORING) {
            warnings.add("inspection passed with items to monitor");
        }
        if (!in.ignoreCheckout() && !in.checkedOutToRider()) {
            blockers.add("vehicle not checked out to them");
        }
        if (!in.licenceOnFile()) {
            blockers.add("no driving licence on file");
        } else if (in.licenceExpiresOn() != null && in.licenceExpiresOn() < in.now()) {
            blockers.add("driving licence expired");
        } else if (in.licenceExpiresOn() != null && in.licenceExpiresOn() <= in.now() + in.expiryReminderDays() * DAY_MS) {
            warnings.add("driving licence expires soon");
        }
        if (in.vehicleDocsBlocking() != null && !in.vehicleDocsBlocking().isEmpty()) {
            blockers.add("vehicle documents expired or missing ("
                    + String.join(", ", in.vehicleDocsBlocking().stream().map(FleetRules::label).toList()) + ")");
        }
        return new Readiness(blockers.isEmpty(), blockers, warnings);
    }

    /** "OUT_OF_SERVICE" → "out of service". */
    public static String label(Enum<?> e) {
        return e == null ? "unknown" : e.name().toLowerCase().replace('_', ' ');
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
