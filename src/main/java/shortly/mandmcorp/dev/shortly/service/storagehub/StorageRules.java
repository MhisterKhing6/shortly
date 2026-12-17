package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import shortly.mandmcorp.dev.shortly.model.storage.StorageCount;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.BookingStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.DueState;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.FeeMode;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemStatus;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.LocationKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/**
 * Storage Hub rules and messages (STORAGE_HUB_BACKEND_SPEC), the backend copy of the frontend's
 * storageRules.ts. Pure, so it is unit-tested; change both together.
 */
public final class StorageRules {

    private StorageRules() {}

    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Africa/Accra");
    public static final long DAY_MS = 86_400_000L;

    // ======================= Roles and actions =======================

    public enum Action {
        VIEW, BOOK, RECEIVE, PHOTO, PAY, AUTHORISE, OPEN_EXCEPTION, MOVE, CHANGE_STATUS, LABEL, COUNT,
        RELEASE, REVERSE_RELEASE, CORRECT, REQUEST_OVERRIDE, DECIDE_OVERRIDE, RESOLVE_EXCEPTION, CLOSE_EXCEPTION,
        LIFT_HOLD, WAIVE_FEES, REPORTS, EXPORT, AUDIT, SEE_CONTACTS, SETUP, STAFF
    }

    private static final Set<StorageRole> ALL = EnumSet.allOf(StorageRole.class);
    private static final Set<StorageRole> SUP = EnumSet.of(StorageRole.SUPERVISOR, StorageRole.ADMIN);

    /** Who can do what (section 2.3). ADMIN can do everything. */
    public static final Map<Action, Set<StorageRole>> ACTIONS = new EnumMap<>(Action.class);
    static {
        ACTIONS.put(Action.VIEW, ALL);
        ACTIONS.put(Action.BOOK, EnumSet.of(StorageRole.INTAKE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.RECEIVE, EnumSet.of(StorageRole.INTAKE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.PHOTO, EnumSet.of(StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.PAY, EnumSet.of(StorageRole.INTAKE, StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.AUTHORISE, EnumSet.of(StorageRole.INTAKE, StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.OPEN_EXCEPTION, EnumSet.of(StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.MOVE, EnumSet.of(StorageRole.STOREKEEPER, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.CHANGE_STATUS, EnumSet.of(StorageRole.STOREKEEPER, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.LABEL, EnumSet.of(StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.COUNT, EnumSet.of(StorageRole.STOREKEEPER, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.RELEASE, EnumSet.of(StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.REVERSE_RELEASE, EnumSet.of(StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.CORRECT, EnumSet.of(StorageRole.STOREKEEPER, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.REQUEST_OVERRIDE, EnumSet.of(StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.RELEASE, StorageRole.SUPERVISOR, StorageRole.ADMIN));
        ACTIONS.put(Action.DECIDE_OVERRIDE, SUP);
        ACTIONS.put(Action.RESOLVE_EXCEPTION, SUP);
        ACTIONS.put(Action.CLOSE_EXCEPTION, EnumSet.of(StorageRole.ADMIN));
        ACTIONS.put(Action.LIFT_HOLD, SUP);
        ACTIONS.put(Action.WAIVE_FEES, SUP);
        ACTIONS.put(Action.REPORTS, EnumSet.of(StorageRole.SUPERVISOR, StorageRole.ADMIN, StorageRole.AUDITOR));
        ACTIONS.put(Action.EXPORT, EnumSet.of(StorageRole.SUPERVISOR, StorageRole.ADMIN, StorageRole.AUDITOR));
        ACTIONS.put(Action.AUDIT, EnumSet.of(StorageRole.SUPERVISOR, StorageRole.ADMIN, StorageRole.AUDITOR));
        ACTIONS.put(Action.SEE_CONTACTS, SUP);
        ACTIONS.put(Action.SETUP, EnumSet.of(StorageRole.ADMIN));
        ACTIONS.put(Action.STAFF, EnumSet.of(StorageRole.ADMIN));
    }

    public static boolean can(Collection<StorageRole> roles, Action action) {
        if (roles == null || roles.isEmpty()) return false;
        if (roles.contains(StorageRole.ADMIN)) return true;
        Set<StorageRole> allowed = ACTIONS.get(action);
        for (StorageRole r : roles) if (allowed.contains(r)) return true;
        return false;
    }

    public static boolean isSupervisor(Collection<StorageRole> roles) {
        return roles != null && (roles.contains(StorageRole.SUPERVISOR) || roles.contains(StorageRole.ADMIN));
    }

    /** The 403 sentence for a refused action. */
    public static String refusal(Action a) {
        String what = switch (a) {
            case VIEW -> "open the Storage Hub";
            case BOOK -> "create or change bookings";
            case RECEIVE -> "receive items";
            case PHOTO -> "add photos";
            case PAY -> "record payments";
            case AUTHORISE -> "add or revoke authorisations";
            case OPEN_EXCEPTION -> "open exceptions";
            case MOVE -> "move items";
            case CHANGE_STATUS -> "change item status";
            case LABEL -> "print labels";
            case COUNT -> "run stock counts";
            case RELEASE -> "release items";
            case REVERSE_RELEASE -> "reverse a release";
            case CORRECT -> "correct custody records";
            case REQUEST_OVERRIDE -> "ask for approvals";
            case DECIDE_OVERRIDE -> "approve requests";
            case RESOLVE_EXCEPTION -> "resolve exceptions";
            case CLOSE_EXCEPTION -> "close exceptions";
            case LIFT_HOLD -> "lift holds";
            case WAIVE_FEES -> "waive or refund fees";
            case REPORTS -> "see reports";
            case EXPORT -> "export data";
            case AUDIT -> "see the audit log";
            case SEE_CONTACTS -> "see full contact details";
            case SETUP -> "change facilities, locations or rules";
            case STAFF -> "manage staff";
        };
        return "Your storage role can't " + what + ".";
    }

    // ======================= Statuses =======================

    /** Items the facility is holding. */
    public static final Set<ItemStatus> HELD = EnumSet.of(ItemStatus.RECEIVED, ItemStatus.IN_STORAGE, ItemStatus.MOVEMENT_PENDING,
            ItemStatus.READY_FOR_COLLECTION, ItemStatus.ON_HOLD, ItemStatus.MISSING, ItemStatus.DAMAGED_REVIEW);
    /** Statuses that block the standard release (BR-09). */
    public static final Set<ItemStatus> BLOCKED_FOR_RELEASE = EnumSet.of(ItemStatus.ON_HOLD, ItemStatus.MISSING,
            ItemStatus.DAMAGED_REVIEW, ItemStatus.EXPECTED, ItemStatus.MOVEMENT_PENDING);
    public static final Set<ItemStatus> TERMINAL = EnumSet.of(ItemStatus.RELEASED, ItemStatus.DECLINED);

    /** Status changes staff can make by hand (FR-011). MISSING, DAMAGED_REVIEW and RELEASED come from other flows. */
    public static final Map<ItemStatus, Set<ItemStatus>> MANUAL_TRANSITIONS = new EnumMap<>(ItemStatus.class);
    static {
        MANUAL_TRANSITIONS.put(ItemStatus.EXPECTED, EnumSet.of(ItemStatus.DECLINED));
        MANUAL_TRANSITIONS.put(ItemStatus.RECEIVED, EnumSet.of(ItemStatus.ON_HOLD, ItemStatus.DECLINED));
        MANUAL_TRANSITIONS.put(ItemStatus.IN_STORAGE, EnumSet.of(ItemStatus.MOVEMENT_PENDING, ItemStatus.READY_FOR_COLLECTION, ItemStatus.ON_HOLD));
        MANUAL_TRANSITIONS.put(ItemStatus.MOVEMENT_PENDING, EnumSet.of(ItemStatus.IN_STORAGE, ItemStatus.ON_HOLD));
        MANUAL_TRANSITIONS.put(ItemStatus.READY_FOR_COLLECTION, EnumSet.of(ItemStatus.IN_STORAGE, ItemStatus.ON_HOLD));
        MANUAL_TRANSITIONS.put(ItemStatus.ON_HOLD, EnumSet.of(ItemStatus.RECEIVED, ItemStatus.IN_STORAGE, ItemStatus.READY_FOR_COLLECTION, ItemStatus.DECLINED));
    }

    public static boolean manualTransitionAllowed(ItemStatus from, ItemStatus to) {
        Set<ItemStatus> s = MANUAL_TRANSITIONS.get(from);
        return s != null && s.contains(to);
    }

    /** Lifting a hold and declining need a supervisor (or an approved LIFT_HOLD override). */
    public static boolean statusChangeNeedsSupervisor(ItemStatus from, ItemStatus to) {
        return from == ItemStatus.ON_HOLD || to == ItemStatus.DECLINED;
    }

    public static BookingStatus bookingStatusOf(boolean cancelled, Collection<ItemStatus> items) {
        if (cancelled) return BookingStatus.CANCELLED;
        if (items == null || items.isEmpty()) return BookingStatus.ACTIVE;
        boolean allTerminal = items.stream().allMatch(TERMINAL::contains);
        if (allTerminal) return BookingStatus.CLOSED;
        if (items.stream().anyMatch(s -> s == ItemStatus.RELEASED)) return BookingStatus.PART_RELEASED;
        return BookingStatus.ACTIVE;
    }

    // ======================= Incidents =======================

    /** Item status when an exception of this category opens. */
    public static ItemStatus incidentItemStatus(String category) {
        String c = upper(category);
        if (c.equals("DAMAGE") || c.equals("DAMAGED")) return ItemStatus.DAMAGED_REVIEW;
        if (c.equals("MISSING")) return ItemStatus.MISSING;
        return ItemStatus.ON_HOLD;
    }

    public static Severity incidentSeverity(String category) {
        String c = upper(category);
        if (c.equals("MISSING") || c.contains("DISPUTED") || c.contains("UNAUTHORI")) return Severity.HIGH;
        if (c.contains("DAMAGE") || c.contains("SEAL") || c.contains("WRONG") || c.contains("PROHIBITED")) return Severity.MEDIUM;
        return Severity.LOW;
    }

    /** Statuses an item can go to when its exception is resolved. */
    public static final Set<ItemStatus> RESOLUTION_ITEM_STATUSES = EnumSet.of(ItemStatus.RECEIVED, ItemStatus.IN_STORAGE,
            ItemStatus.READY_FOR_COLLECTION, ItemStatus.MISSING, ItemStatus.DECLINED);

    public static boolean needsLocation(ItemStatus s) {
        return s == ItemStatus.IN_STORAGE || s == ItemStatus.READY_FOR_COLLECTION;
    }

    public static Map<String, String> incidentProblems(String category, String description, List<String> itemIds, String bookingId) {
        Map<String, String> p = new LinkedHashMap<>();
        if (blank(category)) p.put("category", "Choose what went wrong.");
        if (len(description) < 10) p.put("description", "Describe what happened (at least 10 characters).");
        if ((itemIds == null || itemIds.isEmpty()) && blank(bookingId)) p.put("itemIds", "Choose at least one item or a booking.");
        return p;
    }

    public static Map<String, String> resolutionProblems(String resolution, ItemStatus itemStatus, String locationId) {
        Map<String, String> p = new LinkedHashMap<>();
        if (len(resolution) < 10) p.put("resolution", "Say how it was resolved (at least 10 characters).");
        if (itemStatus == null || !RESOLUTION_ITEM_STATUSES.contains(itemStatus)) p.put("itemStatus", "Choose what happens to the item.");
        else if (needsLocation(itemStatus) && blank(locationId)) p.put("locationId", "Choose where the item goes back.");
        return p;
    }

    public static String overrideReasonProblem(String reason) {
        return len(reason) < 15 ? "Give a reason of at least 15 characters." : null;
    }

    // ======================= Fees and dates =======================

    public static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    public static double sizeFee(StoragePolicy p, String size) {
        if (p.getSizeFees() == null || size == null) return 0;
        Double f = p.getSizeFees().get(upper(size));
        return f == null ? 0 : f;
    }

    /** Base fee at intake (BR-12). */
    public static double baseFeeOf(StoragePolicy p, List<String> itemSizes) {
        FeeMode mode = p.getFeeMode() == null ? FeeMode.NONE : p.getFeeMode();
        return switch (mode) {
            case NONE -> 0;
            case FLAT_PER_ITEM -> round2(p.getFlatFee() * itemSizes.size());
            case BY_SIZE -> round2(itemSizes.stream().mapToDouble(s -> sizeFee(p, s)).sum());
        };
    }

    public static LocalDate localDate(long epochMs, ZoneId zone) {
        return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate();
    }

    /**
     * Late fee: lateFeePerDay for every held item and every day past the due date after graceDays,
     * counted until each item left (released or declined) or now.
     *
     * @param itemEnds for each item still counted: null while held, else when it left
     */
    public static double lateFeeOf(StoragePolicy p, Long dueAt, List<Long> itemEnds, long now, ZoneId zone) {
        if (dueAt == null || p.getLateFeePerDay() <= 0) return 0;
        LocalDate due = localDate(dueAt, zone);
        long days = 0;
        for (Long end : itemEnds) {
            LocalDate last = localDate(end == null ? now : end, zone);
            long late = ChronoUnit.DAYS.between(due, last) - p.getGraceDays();
            if (late > 0) days += late;
        }
        return round2(days * p.getLateFeePerDay());
    }

    public static DueState dueStateOf(Long dueAt, long now, StoragePolicy p, ZoneId zone) {
        if (dueAt == null) return DueState.OK;
        LocalDate due = localDate(dueAt, zone);
        LocalDate today = localDate(now, zone);
        long diff = ChronoUnit.DAYS.between(today, due); // >0 = due in the future
        if (diff < 0 && -diff > p.getAbandonedAfterDays()) return DueState.ABANDONED;
        if (diff < 0) return DueState.OVERDUE;
        if (diff == 0) return DueState.DUE_TODAY;
        if (diff <= p.getReminderDaysBefore()) return DueState.SOON;
        return DueState.OK;
    }

    /** Urgency for sorting due bookings, most urgent first. */
    public static int urgency(DueState s) {
        return switch (s) { case ABANDONED -> 0; case OVERDUE -> 1; case DUE_TODAY -> 2; case SOON -> 3; case OK -> 4; };
    }

    // ======================= Masking (SRS 8.5) =======================

    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) return phone;
        String p = phone.trim();
        if (p.length() <= 4) return "••••";
        if (p.startsWith("+") && p.length() > 8) return p.substring(0, 4) + "•".repeat(p.length() - 8) + p.substring(p.length() - 4);
        return "•••" + p.substring(p.length() - 4);
    }

    public static String maskEmail(String email) {
        return email == null || email.isBlank() ? email : "•••";
    }

    public static String maskStudentId(String id) {
        if (id == null || id.isBlank()) return id;
        String s = id.trim();
        return "•••" + (s.length() <= 3 ? "" : s.substring(s.length() - 3));
    }

    /** "Akua T." from "Akua Tetteh" (labels and public receipts carry no full names). */
    public static String shortName(String name) {
        if (name == null || name.isBlank()) return name;
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 1) return parts[0];
        return parts[0] + " " + Character.toUpperCase(parts[parts.length - 1].charAt(0)) + ".";
    }

    public static String firstName(String name) {
        if (name == null || name.isBlank()) return name;
        return name.trim().split("\\s+")[0];
    }

    // ======================= Scans and refs =======================

    public enum ScanKind { ITEM_TOKEN, LOCATION_TOKEN, ITEM_REF, BOOKING_REF, TEXT }

    public record Scan(ScanKind kind, String value) {}

    private static final Pattern C_PARAM = Pattern.compile("[?&]c=([^&#\\s]+)");
    private static final Pattern ITEM_REF = Pattern.compile("^SH-[A-Z0-9]{2,8}-\\d{6}-\\d{2}$");
    private static final Pattern BOOKING_REF = Pattern.compile("^SH-\\d{4}-\\d{5,}$");

    /** What was scanned or typed: a scan link (…/storage/scan?c=sq_…), a token, a ref, or free text. */
    public static Scan parseScan(String raw) {
        String q = raw == null ? "" : raw.trim();
        Matcher m = C_PARAM.matcher(q);
        if (m.find()) q = java.net.URLDecoder.decode(m.group(1), java.nio.charset.StandardCharsets.UTF_8).trim();
        if (q.startsWith("sq_")) return new Scan(ScanKind.ITEM_TOKEN, q);
        if (q.startsWith("sl_")) return new Scan(ScanKind.LOCATION_TOKEN, q);
        String u = q.toUpperCase(Locale.ROOT);
        if (ITEM_REF.matcher(u).matches()) return new Scan(ScanKind.ITEM_REF, u);
        if (BOOKING_REF.matcher(u).matches()) return new Scan(ScanKind.BOOKING_REF, u);
        return new Scan(ScanKind.TEXT, q);
    }

    public static String bookingRef(int year, long seq) {
        return String.format("SH-%d-%05d", year, seq);
    }

    public static String itemRef(String facilityCode, int facilityNumber, long bookingSeq, int itemNumber) {
        return String.format("SH-%s%02d-%06d-%02d", facilityCode.toUpperCase(Locale.ROOT), facilityNumber, bookingSeq, itemNumber);
    }

    public static String incidentRef(long seq) {
        return String.format("EX-%04d", seq);
    }

    // ======================= Validation =======================

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern GH_PHONE = Pattern.compile("^\\+233\\d{9}$");

    public static boolean validGhanaPhone(String phone) {
        String p = PhoneNumberUtils.normalizeGhana(phone);
        return p != null && GH_PHONE.matcher(p).matches();
    }

    public static Map<String, String> customerProblems(String prefix, String name, String phone, String email) {
        Map<String, String> p = new LinkedHashMap<>();
        if (len(name) < 2) p.put(prefix + "name", "Enter the student's name.");
        if (!validGhanaPhone(phone)) p.put(prefix + "phone", "Enter a valid Ghana phone number.");
        if (!blank(email) && !EMAIL.matcher(email.trim()).matches()) p.put(prefix + "email", "Check the email address.");
        return p;
    }

    /** One item at intake (or receive). photoKinds are the kinds of the photos sent for it. */
    public static Map<String, String> itemProblems(String prefix, String category, String size, String description,
                                                   List<String> photoKinds, String sealNumber, StoragePolicy policy) {
        Map<String, String> p = new LinkedHashMap<>();
        if (category != null && blank(category)) p.put(prefix + "category", "Choose a category.");
        if (size != null && !validSize(size)) p.put(prefix + "size", "Choose a size.");
        if (description != null && len(description) < 5) p.put(prefix + "description", "Describe the item (at least 5 characters).");
        int min = Math.max(1, policy.getMinPhotos());
        if (photoKinds.size() < min) p.put(prefix + "photos", "Take at least " + min + (min == 1 ? " photo." : " photos."));
        else if (photoKinds.stream().noneMatch("OVERALL"::equals)) p.put(prefix + "photos", "Take at least one photo of the whole item.");
        if (policy.isSealRequired() && blank(sealNumber)) p.put(prefix + "sealNumber", "This facility needs a seal number.");
        return p;
    }

    public static boolean validSize(String size) {
        if (blank(size)) return false;
        try {
            shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.ItemSize.valueOf(upper(size));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Field errors for seal numbers used twice in the booking or already on a held item at the facility. */
    public static Map<String, String> duplicateSeals(List<String> seals, Set<String> heldAtFacility) {
        Map<String, String> p = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < seals.size(); i++) {
            String s = seals.get(i);
            if (blank(s)) continue;
            String k = s.trim().toUpperCase(Locale.ROOT);
            if (!seen.add(k)) p.put("items." + i + ".sealNumber", "This seal number is already on another item in this booking.");
            else if (heldAtFacility.contains(k)) p.put("items." + i + ".sealNumber", "This seal number is already on an item in storage.");
        }
        return p;
    }

    public static Map<String, String> consentProblems(String termsVersion, Long acceptedAt, String method, boolean prohibitedDeclared,
                                                      String typedName, String customerName, String currentTermsVersion) {
        Map<String, String> p = new LinkedHashMap<>();
        if (!prohibitedDeclared) p.put("consent.prohibitedDeclared", "The student must confirm they have no prohibited items.");
        if (acceptedAt == null) p.put("consent.acceptedAt", "The student must accept the terms.");
        if (!Objects.equals(termsVersion, currentTermsVersion)) p.put("consent.termsVersion", "The terms changed. Show the student the new terms.");
        if (!"STUDENT_LINK".equalsIgnoreCase(method == null ? "" : method.trim()) && !sameName(typedName, customerName)) {
            p.put("consent.typedName", "Type the student's name exactly as on the booking.");
        }
        return p;
    }

    public static boolean sameName(String a, String b) {
        if (blank(a) || blank(b)) return false;
        return a.trim().replaceAll("\\s+", " ").equalsIgnoreCase(b.trim().replaceAll("\\s+", " "));
    }

    public static boolean isStorable(LocationKind k) {
        return k == LocationKind.SHELF || k == LocationKind.BAY;
    }

    /** Kinds allowed under a parent kind (null = top level). */
    public static Set<LocationKind> childKinds(LocationKind parent) {
        if (parent == null) return EnumSet.of(LocationKind.ZONE, LocationKind.ROOM);
        return switch (parent) {
            case ZONE -> EnumSet.of(LocationKind.ROOM, LocationKind.RACK, LocationKind.BAY);
            case ROOM -> EnumSet.of(LocationKind.RACK, LocationKind.BAY);
            case RACK -> EnumSet.of(LocationKind.SHELF);
            default -> EnumSet.noneOf(LocationKind.class);
        };
    }

    private static final Pattern LOCATION_CODE = Pattern.compile("^[A-Za-z0-9-]{1,20}$");
    private static final Pattern FACILITY_CODE = Pattern.compile("^[A-Za-z0-9]{2,6}$");

    public static Map<String, String> locationProblems(LocationKind kind, LocationKind parentKind, String name, String code,
                                                       Integer capacity, Integer heldNow) {
        Map<String, String> p = new LinkedHashMap<>();
        if (kind == null) p.put("kind", "Choose a kind.");
        else if (!childKinds(parentKind).contains(kind)) {
            p.put(parentKind == null ? "kind" : "parentId", parentKind == null
                    ? "Only a zone or a room can be at the top."
                    : "A " + kind.name().toLowerCase() + " can't go inside a " + parentKind.name().toLowerCase() + ".");
        }
        if (blank(name)) p.put("name", "Enter a name.");
        if (code == null || !LOCATION_CODE.matcher(code.trim()).matches()) p.put("code", "Use 1 to 20 letters, numbers or dashes.");
        if (capacity != null) {
            if (capacity < 1 || capacity > 10_000) p.put("capacity", "Capacity is a whole number from 1 to 10,000, or empty.");
            else if (heldNow != null && capacity < heldNow) p.put("capacity", "It holds " + heldNow + " items now, so capacity can't be lower.");
        }
        return p;
    }

    public static String facilityCodeProblem(String code) {
        return code == null || !FACILITY_CODE.matcher(code.trim()).matches() ? "Use 2 to 6 letters or numbers." : null;
    }

    public static Map<String, String> policyProblems(StoragePolicy p) {
        Map<String, String> e = new LinkedHashMap<>();
        if (p == null) { e.put("policy", "Send the rules."); return e; }
        if (blank(p.getTermsText())) e.put("termsText", "Enter the storage terms.");
        if (p.getMinPhotos() < 1 || p.getMinPhotos() > 10) e.put("minPhotos", "Ask for 1 to 10 photos.");
        if (p.getFeeMode() == null) e.put("feeMode", "Choose how fees work.");
        if (p.getFlatFee() < 0) e.put("flatFee", "A fee can't be negative.");
        if (p.getLateFeePerDay() < 0) e.put("lateFeePerDay", "A fee can't be negative.");
        if (p.getSizeFees() != null) for (Map.Entry<String, Double> f : p.getSizeFees().entrySet()) {
            if (f.getValue() != null && f.getValue() < 0) e.put("sizeFees." + f.getKey(), "A fee can't be negative.");
        }
        if (p.getGraceDays() < 0 || p.getGraceDays() > 365) e.put("graceDays", "Use 0 to 365 days.");
        if (p.getDefaultStorageDays() < 1 || p.getDefaultStorageDays() > 730) e.put("defaultStorageDays", "Use 1 to 730 days.");
        if (p.getAbandonedAfterDays() < 1 || p.getAbandonedAfterDays() > 730) e.put("abandonedAfterDays", "Use 1 to 730 days.");
        if (p.getReminderDaysBefore() < 0 || p.getReminderDaysBefore() > 60) e.put("reminderDaysBefore", "Use 0 to 60 days.");
        return e;
    }

    /** Whether the student would see different terms (so termsVersion must change). */
    public static boolean termsChanged(StoragePolicy before, StoragePolicy after) {
        if (before == null) return true;
        return !Objects.equals(norm(before.getTermsText()), norm(after.getTermsText()))
                || !Objects.equals(before.getProhibitedItems() == null ? List.of() : before.getProhibitedItems(),
                after.getProhibitedItems() == null ? List.of() : after.getProhibitedItems());
    }

    public static String nextTermsVersion(String current) {
        if (current != null && current.matches("^v\\d+$")) return "v" + (Integer.parseInt(current.substring(1)) + 1);
        return "v" + (current == null ? 1 : 2);
    }

    /**
     * Move problem (BR-03, BR-04), or null. The item must be held and not missing; the destination in the same
     * facility, storable, active, not the current location and not full.
     */
    public static String moveProblem(ItemStatus status, String itemFacilityId, String currentLocationId,
                                     String destFacilityId, String destId, LocationKind destKind, boolean destActive,
                                     Integer destCapacity, int destHeld) {
        if (status == ItemStatus.MISSING) return "This item is marked missing. Resolve the exception first.";
        if (status == null || !HELD.contains(status)) return "Only items in storage can be moved.";
        if (!Objects.equals(itemFacilityId, destFacilityId)) return "Choose a location in this facility.";
        if (!isStorable(destKind)) return "Items can only go on a shelf or in a bay.";
        if (!destActive) return "That location is closed.";
        if (Objects.equals(currentLocationId, destId)) return "The item is already there.";
        if (destCapacity != null && destHeld >= destCapacity) return "That location is full.";
        return null;
    }

    public static Map<String, String> authorisationProblems(String name, String phone, String idLast4, Long validFrom, Long validUntil, long now) {
        Map<String, String> p = new LinkedHashMap<>();
        if (len(name) < 2) p.put("name", "Enter the representative's name.");
        if (!validGhanaPhone(phone)) p.put("phone", "Enter a valid Ghana phone number.");
        if (idLast4 == null || !idLast4.trim().matches("^[A-Za-z0-9]{4}$")) p.put("idLast4", "Enter the last 4 characters of their ID.");
        if (validFrom == null) p.put("validFrom", "Choose when it starts.");
        if (validUntil == null) p.put("validUntil", "Choose when it ends.");
        else if (validFrom != null && validUntil <= validFrom) p.put("validUntil", "It must end after it starts.");
        else if (validUntil <= now) p.put("validUntil", "It must end in the future.");
        else if (validFrom != null && validUntil - validFrom > 60 * DAY_MS) p.put("validUntil", "An authorisation lasts at most 60 days.");
        return p;
    }

    /** Why this item can't be released (FR-017, BR-09), or null. */
    public static String itemReleaseBlock(ItemStatus status, boolean overrideApproved, boolean receivedBySameUser,
                                          boolean separateIntakeAndRelease, boolean supervisor) {
        if (status == ItemStatus.RELEASED) return "Already released.";
        if (status == ItemStatus.DECLINED) return "Declined at intake, so it isn't in storage.";
        if (status == ItemStatus.MISSING) return "Marked missing.";
        if (BLOCKED_FOR_RELEASE.contains(status) && !overrideApproved) {
            return switch (status) {
                case ON_HOLD -> "On hold.";
                case DAMAGED_REVIEW -> "Under damage review.";
                case EXPECTED -> "Not received yet.";
                case MOVEMENT_PENDING -> "Being moved.";
                default -> "Can't be released now.";
            };
        }
        if (separateIntakeAndRelease && receivedBySameUser && !supervisor && !overrideApproved) {
            return "You received this item, so someone else must release it.";
        }
        return null;
    }

    public record ItemCheck(String itemId, boolean photoMatches, boolean conditionMatches, Boolean sealMatches) {}

    /**
     * The rest of the release checks (step 5), as field errors. representativeProblem is the authorisation
     * check already worked out by the caller (null when fine or not a representative).
     */
    public static Map<String, String> releaseProblems(StoragePolicy policy, boolean representative, String representativeProblem,
                                                      boolean idChecked, boolean paymentSettled, boolean override,
                                                      List<String> itemIds, Map<String, Boolean> itemHasSeal, List<ItemCheck> checks,
                                                      String typedName, Long acceptedAt, String collectorName) {
        Map<String, String> p = new LinkedHashMap<>();
        if (representative) {
            if (!policy.isAllowRepresentatives()) p.put("collectorType", "This facility doesn't allow collection by a representative.");
            else if (representativeProblem != null) p.put("authorisationId", representativeProblem);
        }
        if (policy.isIdCheckRequired() && !idChecked) p.put("idChecked", "Check the collector's photo ID.");
        if (policy.isPayBeforeRelease() && !paymentSettled && !override) p.put("payment", "Fees are still owed. Take payment or ask a supervisor.");
        Map<String, ItemCheck> byItem = new HashMap<>();
        if (checks != null) for (ItemCheck c : checks) if (c != null && c.itemId() != null) byItem.put(c.itemId(), c);
        for (int i = 0; i < itemIds.size(); i++) {
            String id = itemIds.get(i);
            ItemCheck c = byItem.get(id);
            boolean ok = c != null && c.photoMatches() && c.conditionMatches()
                    && (!Boolean.TRUE.equals(itemHasSeal.get(id)) || Boolean.TRUE.equals(c.sealMatches()));
            if (!ok && !override) p.put("checks." + i, "Compare the photo, condition and seal. If anything doesn't match, open an exception.");
        }
        if (!sameName(typedName, collectorName)) p.put("acknowledgement.typedName", "The collector must type their name: " + collectorName + ".");
        if (acceptedAt == null) p.put("acknowledgement.acceptedAt", "The collector must confirm they received the items.");
        return p;
    }

    // ======================= Stock counts =======================

    /**
     * Compares a count with its snapshot. Matched: scanned where recorded. Missing: expected, not scanned.
     * Misplaced: expected, scanned on another shelf in scope. Unexpected: scanned but not expected here.
     */
    public static StorageCount.Report countDiscrepancies(List<StorageCount.Line> expected, List<StorageCount.Line> scans) {
        StorageCount.Report r = new StorageCount.Report();
        Map<String, StorageCount.Line> found = new LinkedHashMap<>();
        for (StorageCount.Line s : scans) found.put(s.getItemId(), s); // last scan wins
        Set<String> expectedIds = new HashSet<>();
        for (StorageCount.Line e : expected) {
            expectedIds.add(e.getItemId());
            StorageCount.Line s = found.get(e.getItemId());
            StorageCount.Line line = StorageCount.Line.builder().itemId(e.getItemId()).ref(e.getRef()).locationId(e.getLocationId())
                    .foundLocationId(s == null ? null : s.getFoundLocationId()).at(s == null ? null : s.getAt())
                    .byName(s == null ? null : s.getByName()).note(s == null ? null : s.getNote()).build();
            if (s == null) r.getMissing().add(line);
            else if (Objects.equals(s.getFoundLocationId(), e.getLocationId())) r.getMatched().add(line);
            else r.getMisplaced().add(line);
        }
        for (StorageCount.Line s : found.values()) if (!expectedIds.contains(s.getItemId())) r.getUnexpected().add(s);
        return r;
    }

    // ======================= Defaults =======================

    public static StoragePolicy defaultPolicy() {
        Map<String, Double> sizes = new LinkedHashMap<>();
        sizes.put("SMALL", 30.0);
        sizes.put("MEDIUM", 50.0);
        sizes.put("LARGE", 80.0);
        sizes.put("XL", 120.0);
        return StoragePolicy.builder()
                .termsVersion("v1")
                .termsText("Items are stored at the owner's risk beyond what these terms cover. Staff do not open or inspect "
                        + "sealed luggage. Items are released only to the owner or a person they have authorised, after the "
                        + "checks below. Fees are due before collection. Items not collected within the stated period after the "
                        + "due date are treated as abandoned under the facility's procedure.")
                .prohibitedItems(new ArrayList<>(List.of("Cash, jewellery and other valuables", "Perishable food",
                        "Flammable, explosive or hazardous materials", "Weapons and ammunition", "Illegal drugs or items",
                        "Live animals or plants")))
                .sealRequired(false)
                .minPhotos(1)
                .otpRequired(true)
                .idCheckRequired(true)
                .allowRepresentatives(true)
                .separateIntakeAndRelease(false)
                .payBeforeRelease(true)
                .collectionNote("Bring your photo ID and the phone this booking was made with. A representative needs their own photo ID.")
                .feeMode(FeeMode.FLAT_PER_ITEM)
                .flatFee(50)
                .sizeFees(sizes)
                .lateFeePerDay(5)
                .graceDays(3)
                .defaultStorageDays(90)
                .abandonedAfterDays(30)
                .notifyOnIntake(true)
                .reminderDaysBefore(3)
                .maskContacts(true)
                .build();
    }

    // ======================= Helpers =======================

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static int len(String s) {
        return s == null ? 0 : s.trim().length();
    }

    private static String upper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim();
    }
}
