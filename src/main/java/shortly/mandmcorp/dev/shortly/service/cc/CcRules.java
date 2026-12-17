package shortly.mandmcorp.dev.shortly.service.cc;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.SlaState;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketCategory;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcPhoneLine;
import shortly.mandmcorp.dev.shortly.model.cc.CcQaReview;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;

/**
 * Contact centre rules and messages: the backend copy of the frontend's src/utils/ccRules.ts and ccCalls.ts.
 * Pure, so it is unit-tested; change both together.
 */
public final class CcRules {

    private CcRules() {}

    public static final ZoneId ZONE = ZoneId.of("Africa/Accra");
    public static final long MIN = 60_000L;
    public static final long HOUR = 60 * MIN;
    public static final long DAY = 24 * HOUR;
    public static final int REOPEN_DAYS = 7;

    // ======================= Settings =======================

    public static CcSettings defaultSettings() {
        Map<String, CcSettings.Sla> sla = new LinkedHashMap<>();
        sla.put("URGENT", new CcSettings.Sla(30, 24));
        sla.put("HIGH", new CcSettings.Sla(120, 48));
        sla.put("NORMAL", new CcSettings.Sla(240, 72));
        sla.put("LOW", new CcSettings.Sla(1440, 120));
        return CcSettings.builder()
                .callingHours(new CcSettings.Hours("08:00", "19:00"))
                .retryMinutes(List.of(30, 120, 1080))
                .smsOnFirstMiss(true).claimMinutes(15).storageReminderDays(3).followUpSharePct(30)
                .sla(sla).csatEnabled(true).qaPerAgentWeekly(3)
                .recordingNotice("This call may be recorded for quality and training. If you'd rather it wasn't, tell the agent.")
                .agentsAllStations(true)
                .telephonyEnabled(false).provider("africastalking").ringTimeoutSeconds(30).offerSeconds(20)
                .maxWaitSeconds(180).wrapUpSeconds(120).inboundAnyStation(false).menuEnabled(false)
                .recordingEnabled(false).recordingRetentionDays(90).allowInternational(false).dailySpendCap(null)
                .build();
    }

    /** Fills fields an older stored record doesn't have yet. */
    public static CcSettings withDefaults(CcSettings s) {
        CcSettings d = defaultSettings();
        if (s == null) return d;
        if (s.getCallingHours() == null) s.setCallingHours(d.getCallingHours());
        if (s.getRetryMinutes() == null) s.setRetryMinutes(d.getRetryMinutes());
        if (s.getClaimMinutes() <= 0) s.setClaimMinutes(d.getClaimMinutes());
        if (s.getStorageReminderDays() <= 0) s.setStorageReminderDays(d.getStorageReminderDays());
        if (s.getSla() == null) s.setSla(d.getSla());
        if (s.getRecordingNotice() == null) s.setRecordingNotice(d.getRecordingNotice());
        if (s.getProvider() == null) s.setProvider(d.getProvider());
        if (s.getRingTimeoutSeconds() <= 0) s.setRingTimeoutSeconds(d.getRingTimeoutSeconds());
        if (s.getOfferSeconds() <= 0) s.setOfferSeconds(d.getOfferSeconds());
        if (s.getMaxWaitSeconds() <= 0) s.setMaxWaitSeconds(d.getMaxWaitSeconds());
        if (s.getWrapUpSeconds() <= 0) s.setWrapUpSeconds(d.getWrapUpSeconds());
        if (s.getRecordingRetentionDays() <= 0) s.setRecordingRetentionDays(d.getRecordingRetentionDays());
        return s;
    }

    private static final Pattern HHMM = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    public static Map<String, String> settingsProblems(CcSettings s) {
        Map<String, String> p = new LinkedHashMap<>();
        if (s == null) { p.put("settings", "Send the settings."); return p; }
        CcSettings.Hours h = s.getCallingHours();
        if (h == null || !validHhmm(h.getStart())) p.put("callingHours.start", "Use a time like 08:00.");
        if (h == null || !validHhmm(h.getEnd())) p.put("callingHours.end", "Use a time like 19:00.");
        else if (validHhmm(h.getStart()) && h.getEnd().compareTo(h.getStart()) <= 0) p.put("callingHours.end", "Calling hours must end after they start.");
        if (s.getRetryMinutes() == null || s.getRetryMinutes().isEmpty()) p.put("retryMinutes", "Give at least one retry.");
        else for (Integer m : s.getRetryMinutes()) if (m == null || m < 5 || m > 2880) { p.put("retryMinutes", "Each retry is 5 minutes to 2 days."); break; }
        range(p, "claimMinutes", s.getClaimMinutes(), 5, 120, "A claim lasts 5 to 120 minutes.");
        range(p, "storageReminderDays", s.getStorageReminderDays(), 1, 30, "Choose 1 to 30 days.");
        range(p, "followUpSharePct", s.getFollowUpSharePct(), 0, 100, "Choose 0 to 100 %.");
        range(p, "qaPerAgentWeekly", s.getQaPerAgentWeekly(), 0, 20, "Choose 0 to 20 reviews a week.");
        if (s.getSla() == null) p.put("sla", "Set the deadlines for every priority.");
        else for (TicketPriority pr : TicketPriority.values()) {
            CcSettings.Sla x = s.getSla().get(pr.name());
            if (x == null || x.getFirstResponseMinutes() <= 0) p.put("sla." + pr + ".firstResponseMinutes", "Set a first-response time.");
            else if (x.getResolveHours() <= 0) p.put("sla." + pr + ".resolveHours", "Set a resolution time.");
            else if (x.getFirstResponseMinutes() > x.getResolveHours() * 60) p.put("sla." + pr + ".firstResponseMinutes", "The first response must be due before the resolution.");
        }
        range(p, "ringTimeoutSeconds", s.getRingTimeoutSeconds(), 10, 60, "Choose 10 to 60 seconds.");
        range(p, "offerSeconds", s.getOfferSeconds(), 10, 60, "Choose 10 to 60 seconds.");
        range(p, "maxWaitSeconds", s.getMaxWaitSeconds(), 30, 900, "Choose 30 to 900 seconds.");
        range(p, "wrapUpSeconds", s.getWrapUpSeconds(), 30, 600, "Choose 30 to 600 seconds.");
        range(p, "recordingRetentionDays", s.getRecordingRetentionDays(), 7, 365, "Choose 7 to 365 days.");
        if (s.getDailySpendCap() != null && s.getDailySpendCap() < 0) p.put("dailySpendCap", "The cap can't be negative.");
        if (s.isRecordingEnabled() && blank(s.getRecordingNote()))
            p.put("recordingNote", "Note the date and the legal adviser before switching recording on.");
        return p;
    }

    private static void range(Map<String, String> p, String f, int v, int lo, int hi, String msg) {
        if (v < lo || v > hi) p.put(f, msg);
    }

    public static boolean validHhmm(String s) {
        return s != null && HHMM.matcher(s).matches();
    }

    // ======================= Calling hours =======================

    public static boolean withinHours(CcSettings.Hours h, long at) {
        if (h == null || !validHhmm(h.getStart()) || !validHhmm(h.getEnd())) return true;
        LocalTime t = Instant.ofEpochMilli(at).atZone(ZONE).toLocalTime();
        return !t.isBefore(LocalTime.parse(h.getStart())) && t.isBefore(LocalTime.parse(h.getEnd()));
    }

    /** The message when calling now is outside calling hours, or null. */
    public static String callingHoursProblems(CcSettings s, long at) {
        CcSettings.Hours h = s.getCallingHours();
        if (withinHours(h, at)) return null;
        return "It's outside calling hours (" + h.getStart() + "–" + h.getEnd() + "). Call back then.";
    }

    /** The first moment at or after `at` that is within calling hours. */
    public static long nextOpening(CcSettings.Hours h, long at) {
        if (withinHours(h, at)) return at;
        ZonedDateTime z = Instant.ofEpochMilli(at).atZone(ZONE);
        LocalTime start = LocalTime.parse(h.getStart());
        LocalDate day = z.toLocalTime().isBefore(start) ? z.toLocalDate() : z.toLocalDate().plusDays(1);
        return day.atTime(start).atZone(ZONE).toInstant().toEpochMilli();
    }

    /** Line opening hours on a weekday: the line's own, else the company calling hours. */
    public static CcSettings.Hours lineHours(CcPhoneLine line, CcSettings s, long at) {
        if (line == null || line.getHours() == null || line.getHours().isEmpty()) return s.getCallingHours();
        DayOfWeek d = Instant.ofEpochMilli(at).atZone(ZONE).getDayOfWeek();
        return line.getHours().get(d.name());
    }

    public static boolean lineOpen(CcPhoneLine line, CcSettings s, long at) {
        if (line != null && line.getHours() != null && !line.getHours().isEmpty()) {
            CcSettings.Hours h = lineHours(line, s, at);
            return h != null && withinHours(h, at);
        }
        return withinHours(s.getCallingHours(), at);
    }

    /** The next time the line opens (looks up to 7 days ahead). */
    public static long lineNextOpening(CcPhoneLine line, CcSettings s, long at) {
        if (line == null || line.getHours() == null || line.getHours().isEmpty()) return nextOpening(s.getCallingHours(), at);
        ZonedDateTime z = Instant.ofEpochMilli(at).atZone(ZONE);
        for (int i = 0; i < 8; i++) {
            LocalDate day = z.toLocalDate().plusDays(i);
            CcSettings.Hours h = line.getHours().get(day.getDayOfWeek().name());
            if (h == null || !validHhmm(h.getStart())) continue;
            long open = day.atTime(LocalTime.parse(h.getStart())).atZone(ZONE).toInstant().toEpochMilli();
            long close = day.atTime(LocalTime.parse(h.getEnd())).atZone(ZONE).toInstant().toEpochMilli();
            if (at < open) return open;
            if (at < close) return at;
        }
        return nextOpening(s.getCallingHours(), at);
    }

    public static String hhmm(long at) {
        LocalTime t = Instant.ofEpochMilli(at).atZone(ZONE).toLocalTime();
        return String.format("%02d:%02d", t.getHour(), t.getMinute());
    }

    public static String ymd(long at) {
        return Instant.ofEpochMilli(at).atZone(ZONE).toLocalDate().toString();
    }

    public static long startOfDay(long at) {
        return Instant.ofEpochMilli(at).atZone(ZONE).toLocalDate().atStartOfDay(ZONE).toInstant().toEpochMilli();
    }

    // ======================= Phones =======================

    /** 0XXXXXXXXX for a Ghana number; other input comes back trimmed (international numbers keep +). */
    public static String normPhone(String raw) {
        if (raw == null) return null;
        String p = raw.trim().replaceAll("[\\s\\-().]", "");
        if (p.isEmpty()) return null;
        if (p.startsWith("00")) p = "+" + p.substring(2);
        if (p.startsWith("+233") && p.length() == 13) return "0" + p.substring(4);
        if (p.startsWith("233") && p.length() == 12) return "0" + p.substring(3);
        if (p.length() == 9 && p.matches("\\d+")) return "0" + p;
        return p;
    }

    public static boolean validGhanaPhone(String raw) {
        String p = normPhone(raw);
        return p != null && p.matches("^0[2-5]\\d{8}$");
    }

    /** E.164 for dialling: +233XXXXXXXXX. */
    public static String e164(String raw) {
        String p = normPhone(raw);
        if (p == null) return null;
        if (p.matches("^0\\d{9}$")) return "+233" + p.substring(1);
        return p.startsWith("+") ? p : "+" + p;
    }

    public static boolean isGhana(String raw) {
        String e = e164(raw);
        return e != null && e.matches("^\\+233\\d{9}$");
    }

    /** All the ways a number may be stored on parcels (0…, +233…, 233…). */
    public static List<String> phoneVariants(String raw) {
        String p = normPhone(raw);
        if (p == null) return List.of();
        if (!p.matches("^0\\d{9}$")) return List.of(p);
        String n = p.substring(1);
        return List.of(p, "+233" + n, "233" + n, n);
    }

    public static String maskPhone(String raw) {
        String p = normPhone(raw);
        if (p == null || p.length() < 4) return "••••";
        return "•••" + p.substring(p.length() - 4);
    }

    // ======================= Dispositions (spec 3) =======================

    /** "INBOUND" stands for an inbound call with no task. */
    public static final String INBOUND = "INBOUND";

    public record Disposition(String code, String label, boolean reached, Set<String> kinds, List<String> fields,
                              boolean needsParcel, String effect) {}

    private static final Set<String> DELIVERY = Set.of("PRE_DELIVERY", "FAILED_DELIVERY", "ADDRESS_FIX", "CALLBACK", INBOUND);
    private static final Set<String> OUTBOUND_ALL = Set.of("FAILED_DELIVERY", "TICKET", "CALLBACK", "ADDRESS_FIX", "PRE_DELIVERY", "STORAGE_REMINDER", "FOLLOW_UP");
    private static final Set<String> ALL_KINDS;
    static {
        Set<String> s = new LinkedHashSet<>(OUTBOUND_ALL);
        s.add(INBOUND);
        ALL_KINDS = Set.copyOf(s);
    }

    public static final Map<String, Disposition> DISPOSITIONS = new LinkedHashMap<>();
    private static void d(String code, String label, boolean reached, Set<String> kinds, List<String> fields, boolean parcel, String effect) {
        DISPOSITIONS.put(code, new Disposition(code, label, reached, kinds, fields, parcel, effect));
    }
    static {
        d("CONFIRMED_HOME", "Confirmed home delivery", true, DELIVERY, List.of("date"), true, "Delivery date set. The customer gets a confirmation SMS.");
        d("CHOSE_PICKUP", "Will pick up at the station", true, DELIVERY, List.of(), true, "Changed to station pickup, no delivery fee. The customer gets the pickup SMS.");
        d("RESCHEDULED", "New delivery date", true, DELIVERY, List.of("date"), true, "New delivery date set. The customer gets a confirmation SMS.");
        d("ADDRESS_UPDATED", "Address updated", true, DELIVERY, List.of("address"), true, "Address saved. If there's no map pin, the customer gets a location link.");
        d("LOCATION_LINK_SENT", "Sent a location link", true, DELIVERY, List.of(), true, "The customer gets a location link. If no pin comes back in 4 hours, it comes back to the queue.");
        d("CALLBACK_REQUESTED", "Call back later", true, ALL_KINDS, List.of("callbackAt"), false, "A callback is added for the time chosen.");
        d("WILL_COLLECT", "Will collect", true, Set.of("STORAGE_REMINDER", "PRE_DELIVERY", "CALLBACK", "FAILED_DELIVERY", INBOUND), List.of("collectBy"), true, "A reminder is added for the day after.");
        d("REFUSED", "Refused the parcel", true, DELIVERY, List.of(), true, "The station starts a return to the sender.");
        d("WRONG_NUMBER", "Wrong number", false, OUTBOUND_ALL, List.of(), false, "The alternative number is tried, or the station gets the right number from the sender.");
        d("NO_ANSWER", "No answer", false, OUTBOUND_ALL, List.of(), false, "Retried later. The customer gets an SMS after the first miss.");
        d("BUSY", "Busy", false, OUTBOUND_ALL, List.of(), false, "Retried later.");
        d("SWITCHED_OFF", "Switched off / unreachable", false, OUTBOUND_ALL, List.of(), false, "Retried later. The customer gets an SMS after the first miss.");
        d("NOT_RECEIVED", "Says they didn't receive it", true, Set.of("FOLLOW_UP", "CALLBACK", "TICKET", INBOUND), List.of(), true, "An urgent complaint goes to the station today.");
        d("COMPLAINT", "Complaint", true, ALL_KINDS, List.of("complaintCategory"), false, "A complaint ticket is opened.");
        d("TICKET_UPDATE", "Updated on their complaint", true, Set.of("TICKET", "CALLBACK", INBOUND), List.of(), false, "A note is added to the ticket.");
        d("TICKET_RESOLVED", "Complaint resolved", true, Set.of("TICKET", "CALLBACK", INBOUND), List.of(), false, "A note is added. Record the resolution on the ticket.");
        d("CONFIRMED_RECEIVED", "Confirmed they received it", true, Set.of("FOLLOW_UP", "CALLBACK", INBOUND), List.of(), false, "Nothing else.");
        d("ENQUIRY_ANSWERED", "Question answered", true, ALL_KINDS, List.of(), false, "Nothing else.");
    }

    public static final Set<String> PARCEL_CHANGING = Set.of("CONFIRMED_HOME", "CHOSE_PICKUP", "RESCHEDULED", "ADDRESS_UPDATED",
            "WILL_COLLECT", "REFUSED", "NOT_RECEIVED", "LOCATION_LINK_SENT");
    public static final Set<String> UNREACHED_RETRY = Set.of("NO_ANSWER", "BUSY", "SWITCHED_OFF");
    public static final Set<String> REACHED_DELIVERY = Set.of("CONFIRMED_HOME", "CHOSE_PICKUP", "RESCHEDULED", "ADDRESS_UPDATED", "REFUSED");
    public static final Set<TaskKind> DELIVERY_WORK = EnumSet.of(TaskKind.PRE_DELIVERY, TaskKind.FAILED_DELIVERY, TaskKind.ADDRESS_FIX, TaskKind.CALLBACK);

    public static boolean reached(String disposition) {
        Disposition d = DISPOSITIONS.get(disposition);
        return d != null && d.reached();
    }

    /** Field errors for an attempt (dispositionProblems). kind is a TaskKind name or INBOUND. */
    public static Map<String, String> dispositionProblems(String kind, String disposition, Map<String, Object> fields,
                                                          String complaintCategory, boolean hasParcel, boolean hasTicket,
                                                          Long startedAt, Long endedAt, long now, CcSettings s) {
        Map<String, String> p = new LinkedHashMap<>();
        Disposition d = disposition == null ? null : DISPOSITIONS.get(disposition);
        if (d == null) { p.put("disposition", "Choose what happened on the call."); return p; }
        if (!d.kinds().contains(kind)) p.put("disposition", "That outcome doesn't fit this kind of work.");
        if (startedAt != null && endedAt != null && endedAt < startedAt) p.put("endedAt", "The call can't end before it started.");
        Map<String, Object> f = fields == null ? Map.of() : fields;
        for (String field : d.fields()) {
            switch (field) {
                case "date" -> {
                    LocalDate day = parseDate(f.get("date"));
                    if (day == null) p.put("fields.date", "Choose the delivery date.");
                    else if (day.isBefore(LocalDate.ofInstant(Instant.ofEpochMilli(now), ZONE))) p.put("fields.date", "Choose today or a later date.");
                }
                case "address" -> { if (blank(str(f.get("address"))) || str(f.get("address")).trim().length() < 5) p.put("fields.address", "Enter the address (at least 5 characters)."); }
                case "callbackAt" -> {
                    Long at = toLong(f.get("callbackAt"));
                    if (at == null) p.put("fields.callbackAt", "Choose when to call back.");
                    else if (at <= now) p.put("fields.callbackAt", "Choose a time in the future.");
                    else if (!withinHours(s.getCallingHours(), at)) p.put("fields.callbackAt", "Choose a time within calling hours (" + s.getCallingHours().getStart() + "–" + s.getCallingHours().getEnd() + ").");
                }
                case "collectBy" -> {
                    LocalDate day = parseDate(f.get("collectBy"));
                    if (day == null) p.put("fields.collectBy", "Choose when they'll collect.");
                    else if (day.isBefore(LocalDate.ofInstant(Instant.ofEpochMilli(now), ZONE))) p.put("fields.collectBy", "Choose today or a later date.");
                }
                case "complaintCategory" -> { if (parseCategory(complaintCategory) == null) p.put("complaintCategory", "Choose what the complaint is about."); }
                default -> { }
            }
        }
        if (PARCEL_CHANGING.contains(disposition) && !hasParcel && !p.containsKey("disposition")) p.put("parcelId", "Choose the parcel this is about");
        if ((disposition.equals("TICKET_UPDATE") || disposition.equals("TICKET_RESOLVED")) && !hasTicket) p.put("ticketId", "Choose the complaint this is about.");
        return p;
    }

    /** The next retry time after `attempts` unanswered calls, or null when retries ran out. */
    public static Long nextRetry(int attempts, long now, CcSettings s) {
        List<Integer> r = s.getRetryMinutes();
        if (r == null || attempts < 1 || attempts > r.size()) return null;
        return nextOpening(s.getCallingHours(), now + r.get(attempts - 1) * MIN);
    }

    /** Pre-fill for the outcome form from the provider's result (telephony spec 4, step 5). */
    public static String suggestedOutcome(CallStatus status, String endReason) {
        if (status == CallStatus.BUSY) return "BUSY";
        String r = endReason == null ? "" : endReason.toUpperCase(Locale.ROOT);
        if (r.contains("UNALLOCATED") || r.contains("INVALID") || r.contains("NOT_EXIST") || r.contains("WRONG")) return "WRONG_NUMBER";
        if (r.contains("ABSENT") || r.contains("UNREACHABLE") || r.contains("SWITCHED") || r.contains("NOT_REACHABLE") || r.contains("OFF")) return "SWITCHED_OFF";
        return "NO_ANSWER";
    }

    /** Answered for 20 seconds or more, but saved as not reached. */
    public static boolean outcomeMismatch(Boolean answered, Integer talkSeconds, String disposition) {
        return Boolean.TRUE.equals(answered) && talkSeconds != null && talkSeconds >= 20 && !reached(disposition);
    }

    // ======================= Queue =======================

    public static boolean claimValid(CcTask t, long now, CcSettings s) {
        return t.getClaimedById() != null && t.getClaimedAt() != null && now - t.getClaimedAt() < s.getClaimMinutes() * MIN;
    }

    public static boolean isWorkable(CcTask t, String meId, long now, CcSettings s) {
        return waitReason(t, meId, now, s) == null;
    }

    public static String waitReason(CcTask t, String meId, long now, CcSettings s) {
        if (t.getStatus() != TaskStatus.OPEN) return "Finished";
        if (claimValid(t, now, s) && !Objects.equals(t.getClaimedById(), meId)) return "With " + t.getClaimedByName();
        if (t.getNotBefore() != null && t.getNotBefore() > now) return "Retry at " + hhmm(t.getNotBefore());
        if (!withinHours(s.getCallingHours(), now)) return "Outside calling hours";
        return null;
    }

    private static final Map<TaskKind, Integer> KIND_BASE = new EnumMap<>(TaskKind.class);
    static {
        KIND_BASE.put(TaskKind.FAILED_DELIVERY, 60);
        KIND_BASE.put(TaskKind.CALLBACK, 50);
        KIND_BASE.put(TaskKind.TICKET, 40);
        KIND_BASE.put(TaskKind.ADDRESS_FIX, 35);
        KIND_BASE.put(TaskKind.PRE_DELIVERY, 30);
        KIND_BASE.put(TaskKind.STORAGE_REMINDER, 20);
        KIND_BASE.put(TaskKind.FOLLOW_UP, 10);
    }

    public static CcTask.Priority taskPriority(CcTask t, long now) {
        List<String> reasons = new ArrayList<>();
        int score = KIND_BASE.getOrDefault(t.getKind(), 10);
        reasons.add(kindLabel(t.getKind()));
        if (t.getKind() == TaskKind.TICKET && t.getTicketPriority() != null) {
            int add = switch (t.getTicketPriority()) { case URGENT -> 40; case HIGH -> 20; case NORMAL -> 0; case LOW -> -10; };
            score += add;
            if (add != 0) reasons.add(cap(t.getTicketPriority().name()) + " complaint");
        }
        if (t.getDueAt() != null && t.getDueAt() < now) {
            long late = (now - t.getDueAt()) / MIN;
            score += (int) Math.min(30, late / 10);
            if (late >= 5) reasons.add("Overdue by " + duration(late));
        }
        if (t.getCodAmount() != null && t.getCodAmount() > 0) {
            score += 10;
            reasons.add("GHS " + money(t.getCodAmount()) + " to collect");
        }
        if (t.getAttempts() > 0) reasons.add(t.getAttempts() + (t.getAttempts() == 1 ? " try so far" : " tries so far"));
        return new CcTask.Priority(score, reasons);
    }

    public static String kindLabel(TaskKind k) {
        return switch (k) {
            case FAILED_DELIVERY -> "Failed delivery";
            case TICKET -> "Complaint";
            case CALLBACK -> "Callback";
            case ADDRESS_FIX -> "Needs a map pin";
            case PRE_DELIVERY -> "Before delivery";
            case STORAGE_REMINDER -> "Uncollected parcel";
            case FOLLOW_UP -> "After delivery";
        };
    }

    // ======================= Tickets =======================

    public static final Map<TicketCategory, TicketPriority> CATEGORY_PRIORITY = new EnumMap<>(TicketCategory.class);
    static {
        CATEGORY_PRIORITY.put(TicketCategory.DELAY, TicketPriority.NORMAL);
        CATEGORY_PRIORITY.put(TicketCategory.NOT_RECEIVED, TicketPriority.URGENT);
        CATEGORY_PRIORITY.put(TicketCategory.DAMAGED, TicketPriority.HIGH);
        CATEGORY_PRIORITY.put(TicketCategory.MISSING_ITEM, TicketPriority.HIGH);
        CATEGORY_PRIORITY.put(TicketCategory.RIDER_CONDUCT, TicketPriority.HIGH);
        CATEGORY_PRIORITY.put(TicketCategory.PAYMENT, TicketPriority.HIGH);
        CATEGORY_PRIORITY.put(TicketCategory.WRONG_ADDRESS, TicketPriority.NORMAL);
        CATEGORY_PRIORITY.put(TicketCategory.RETURN, TicketPriority.NORMAL);
        CATEGORY_PRIORITY.put(TicketCategory.STATION_SERVICE, TicketPriority.NORMAL);
        CATEGORY_PRIORITY.put(TicketCategory.OTHER, TicketPriority.LOW);
    }

    /** Categories that go to the station manager straight away. */
    public static final Set<TicketCategory> STATION_CATEGORIES = EnumSet.of(TicketCategory.DAMAGED, TicketCategory.MISSING_ITEM,
            TicketCategory.WRONG_ADDRESS, TicketCategory.RETURN, TicketCategory.STATION_SERVICE);

    public static final Map<String, String> RESOLUTION_LABEL = new LinkedHashMap<>();
    static {
        RESOLUTION_LABEL.put("INFO_GIVEN", "Explained / information given");
        RESOLUTION_LABEL.put("DELIVERED", "Parcel delivered");
        RESOLUTION_LABEL.put("REDELIVERY", "Redelivery arranged");
        RESOLUTION_LABEL.put("RETURNED", "Returned to sender");
        RESOLUTION_LABEL.put("REPLACED", "Item replaced");
        RESOLUTION_LABEL.put("REFUND", "Refund");
        RESOLUTION_LABEL.put("COMPENSATION", "Compensation");
        RESOLUTION_LABEL.put("STAFF_ACTION", "Staff action taken");
        RESOLUTION_LABEL.put("NO_FAULT", "No fault found");
        RESOLUTION_LABEL.put("CUSTOMER_UNREACHABLE", "Customer unreachable");
        RESOLUTION_LABEL.put("DUPLICATE", "Duplicate ticket");
        RESOLUTION_LABEL.put("OTHER", "Other");
    }
    public static final Set<String> MONEY_RESOLUTIONS = Set.of("REFUND", "COMPENSATION");

    public static final Set<TicketStatus> ACTIVE_TICKET = EnumSet.of(TicketStatus.OPEN, TicketStatus.WAITING_CUSTOMER,
            TicketStatus.WAITING_STATION, TicketStatus.ESCALATED);

    public record Deadlines(long firstResponseDueAt, long resolveDueAt) {}

    public static Deadlines ticketDeadlines(TicketPriority p, long openedAt, CcSettings s) {
        CcSettings.Sla sla = s.getSla() == null ? null : s.getSla().get(p.name());
        if (sla == null) sla = defaultSettings().getSla().get(p.name());
        return new Deadlines(openedAt + sla.getFirstResponseMinutes() * MIN, openedAt + sla.getResolveHours() * HOUR);
    }

    /** OK / AT_RISK (75 % of the time used) / BREACHED, or MET / MISSED once resolved. */
    public static SlaState slaState(CcTicket t, long now) {
        if (t.getResolveDueAt() == null || t.getOpenedAt() == null) return SlaState.OK;
        if (t.getResolvedAt() != null) return t.getResolvedAt() <= t.getResolveDueAt() ? SlaState.MET : SlaState.MISSED;
        if (t.getStatus() == TicketStatus.CLOSED) return SlaState.MET;
        if (now > t.getResolveDueAt()) return SlaState.BREACHED;
        if (t.getFirstResponseAt() == null && t.getFirstResponseDueAt() != null && now > t.getFirstResponseDueAt()) return SlaState.BREACHED;
        long span = t.getResolveDueAt() - t.getOpenedAt();
        if (span > 0 && (now - t.getOpenedAt()) >= 0.75 * span) return SlaState.AT_RISK;
        if (t.getFirstResponseAt() == null && t.getFirstResponseDueAt() != null) {
            long fs = t.getFirstResponseDueAt() - t.getOpenedAt();
            if (fs > 0 && (now - t.getOpenedAt()) >= 0.75 * fs) return SlaState.AT_RISK;
        }
        return SlaState.OK;
    }

    public static boolean responseOverdue(CcTicket t, long now) {
        return t.getFirstResponseAt() == null && t.getFirstResponseDueAt() != null && now > t.getFirstResponseDueAt()
                && ACTIVE_TICKET.contains(t.getStatus());
    }

    public static Map<String, String> ticketProblems(String category, String priority, String summary, String phone,
                                                     String parcelId, String channel) {
        Map<String, String> p = new LinkedHashMap<>();
        if (parseCategory(category) == null) p.put("category", "Choose what the complaint is about.");
        if (!blank(priority) && parseEnum(TicketPriority.class, priority) == null) p.put("priority", "Choose a priority.");
        if (blank(summary) || summary.trim().length() < 10) p.put("summary", "Describe the complaint (at least 10 characters).");
        else if (summary.length() > 2000) p.put("summary", "Keep it under 2000 characters.");
        if (blank(phone) && blank(parcelId)) p.put("phone", "Enter the customer's phone number or choose a parcel.");
        else if (!blank(phone) && !validGhanaPhone(phone)) p.put("phone", "Enter a valid Ghana phone number.");
        if (!blank(channel) && parseEnum(shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketChannel.class, channel) == null)
            p.put("channel", "Choose how the customer got in touch.");
        return p;
    }

    public static Map<String, String> resolveProblems(CcTicket t, String code, String note, Double amount,
                                                      boolean isSupervisor, boolean contactedCustomer) {
        Map<String, String> p = new LinkedHashMap<>();
        if (code == null || !RESOLUTION_LABEL.containsKey(code)) { p.put("code", "Choose how it was resolved."); return p; }
        if (blank(note) || note.trim().length() < 10) p.put("note", "Say what was done (at least 10 characters).");
        if (MONEY_RESOLUTIONS.contains(code)) {
            if (!isSupervisor) p.put("code", "Refunds and compensation need a supervisor.");
            else if (amount == null || amount <= 0) p.put("compensationAmount", "Enter the amount.");
        }
        if (!contactedCustomer && !code.equals("DUPLICATE") && !code.equals("CUSTOMER_UNREACHABLE"))
            p.put("code", "Tell the customer before resolving: call them or add a note that you spoke to them.");
        return p;
    }

    public static TicketCategory parseCategory(String s) {
        return parseEnum(TicketCategory.class, s);
    }

    // ======================= QA =======================

    public record QaItem(String key, String label, int weight, boolean critical) {}

    public static final List<QaItem> QA_FORM = List.of(
            new QaItem("identity", "Identity check", 10, true),
            new QaItem("accuracy", "Accuracy", 25, true),
            new QaItem("resolution", "Resolution", 20, false),
            new QaItem("professionalism", "Professionalism", 15, false),
            new QaItem("records", "Record accuracy", 15, false),
            new QaItem("escalation", "Escalation", 10, false),
            new QaItem("callControl", "Call control", 5, false));
    public static final int QA_PASS = 80;

    /** Weighted total out of 100; a critical failure scores 0. */
    public static int qaTotal(List<CcQaReview.Score> scores, boolean criticalFail) {
        if (criticalFail) return 0;
        Map<String, Integer> byKey = new HashMap<>();
        if (scores != null) for (CcQaReview.Score s : scores) if (s != null && s.getKey() != null) byKey.put(s.getKey(), s.getScore());
        double total = 0;
        for (QaItem i : QA_FORM) total += i.weight() * byKey.getOrDefault(i.key(), 0) / 100.0;
        return (int) Math.round(total);
    }

    public static Map<String, String> qaProblems(List<CcQaReview.Score> scores, boolean criticalFail, String comments) {
        Map<String, String> p = new LinkedHashMap<>();
        Map<String, CcQaReview.Score> byKey = new HashMap<>();
        if (scores != null) for (CcQaReview.Score s : scores) if (s != null && s.getKey() != null) byKey.put(s.getKey(), s);
        for (int i = 0; i < QA_FORM.size(); i++) {
            QaItem item = QA_FORM.get(i);
            CcQaReview.Score s = byKey.get(item.key());
            if (s == null) p.put("scores." + item.key(), "Score " + item.label().toLowerCase(Locale.ROOT) + ".");
            else if (s.getScore() < 0 || s.getScore() > 100) p.put("scores." + item.key(), "Score 0 to 100.");
            else if (s.getScore() < 100 && blank(s.getNote())) p.put("scores." + item.key(), "Say what was missed.");
        }
        for (String k : byKey.keySet()) if (QA_FORM.stream().noneMatch(i -> i.key().equals(k))) p.put("scores." + k, "Unknown item.");
        if (criticalFail && blank(comments)) p.put("comments", "Explain the critical failure.");
        return p;
    }

    // ======================= Templates and articles =======================

    public static final List<String> TEMPLATE_FIELDS = List.of("customerName", "parcelId", "stationName", "stationPhone",
            "trackingLink", "locationLink", "amount", "date", "agentName", "ticketRef");
    public static final Set<String> SYSTEM_TEMPLATES = Set.of("tpl-missed", "tpl-confirm", "tpl-pickup", "tpl-location",
            "tpl-storage", "tpl-ticket", "tpl-csat", "tpl-missed-inbound");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([^}]*?)\\s*}}");

    public static Map<String, String> templateProblems(String name, String channel, String body) {
        Map<String, String> p = new LinkedHashMap<>();
        if (blank(name)) p.put("name", "Give the template a name.");
        else if (name.length() > 60) p.put("name", "Keep the name under 60 characters.");
        if (parseEnum(shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel.class, channel) == null
                || "CALL".equalsIgnoreCase(channel)) p.put("channel", "Choose SMS or WhatsApp.");
        if (blank(body)) p.put("body", "Write the message.");
        else if (body.length() > 640) p.put("body", "Keep it under 640 characters.");
        else {
            Matcher m = PLACEHOLDER.matcher(body);
            while (m.find()) if (!TEMPLATE_FIELDS.contains(m.group(1))) { p.put("body", "Unknown field {{" + m.group(1) + "}}."); break; }
        }
        return p;
    }

    public static boolean hasPlaceholder(String body) {
        return body != null && PLACEHOLDER.matcher(body).find();
    }

    public static String fill(String body, Map<String, String> values) {
        if (body == null) return null;
        Matcher m = PLACEHOLDER.matcher(body);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = values == null ? null : values.get(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? "" : v));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll(" {2,}", " ").trim();
    }

    /** Ranked search: title words count 3, tags 2, body 1. */
    public static <T> List<T> searchArticles(List<T> articles, String q, java.util.function.Function<T, String> title,
                                             java.util.function.Function<T, List<String>> tags, java.util.function.Function<T, String> body) {
        if (blank(q)) return articles;
        String[] words = q.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<Map.Entry<T, Integer>> scored = new ArrayList<>();
        for (T a : articles) {
            String t = nz(title.apply(a)).toLowerCase(Locale.ROOT);
            String b = nz(body.apply(a)).toLowerCase(Locale.ROOT);
            String tg = String.join(" ", tags.apply(a) == null ? List.of() : tags.apply(a)).toLowerCase(Locale.ROOT);
            int s = 0;
            for (String w : words) {
                if (t.contains(w)) s += 3;
                if (tg.contains(w)) s += 2;
                if (b.contains(w)) s += 1;
            }
            if (s > 0) scored.add(Map.entry(a, s));
        }
        scored.sort((x, y) -> y.getValue() - x.getValue());
        return scored.stream().map(Map.Entry::getKey).toList();
    }

    // ======================= Phone lines and calls (ccCalls.ts) =======================

    public static Map<String, String> lineProblems(String number, String label, boolean isDefault, boolean outboundEnabled,
                                                   boolean numberTaken, String officeId) {
        Map<String, String> p = new LinkedHashMap<>();
        if (!validGhanaPhone(number)) p.put("number", "Enter a valid Ghana number.");
        else if (numberTaken) p.put("number", "Another line already uses this number.");
        if (blank(label)) p.put("label", "Give the number a name, such as \"Main line\".");
        else if (label.trim().length() > 40) p.put("label", "Keep the name to 40 characters.");
        if (isDefault && !outboundEnabled) p.put("outboundEnabled", "The main number must allow outgoing calls.");
        if (blank(officeId)) p.put("officeId", "Choose the station.");
        return p;
    }

    /** The station number the customer will see (pickOutboundLine). */
    public static CcPhoneLine pickOutboundLine(List<CcPhoneLine> stationLines, String calledLineId) {
        if (stationLines == null || stationLines.isEmpty()) return null;
        if (calledLineId != null) for (CcPhoneLine l : stationLines) if (l.getId().equals(calledLineId) && l.isOutboundEnabled()) return l;
        for (CcPhoneLine l : stationLines) if (l.isDefault() && l.isOutboundEnabled()) return l;
        for (CcPhoneLine l : stationLines) if (l.isOutboundEnabled()) return l;
        return null;
    }

    public static final Set<CallStatus> FINAL_STATUSES = EnumSet.of(CallStatus.COMPLETED, CallStatus.NO_ANSWER, CallStatus.BUSY,
            CallStatus.FAILED, CallStatus.CANCELLED, CallStatus.MISSED, CallStatus.AFTER_HOURS);
    public static final Set<CallStatus> LIVE_STATUSES = EnumSet.of(CallStatus.INITIATED, CallStatus.RINGING, CallStatus.QUEUED,
            CallStatus.OFFERED, CallStatus.IN_PROGRESS);

    private static int rank(Direction dir, CallStatus s) {
        if (FINAL_STATUSES.contains(s)) return 10;
        if (dir == Direction.OUTBOUND) return switch (s) { case INITIATED -> 0; case RINGING -> 1; case IN_PROGRESS -> 2; default -> -1; };
        return switch (s) { case QUEUED, OFFERED -> 0; case IN_PROGRESS -> 2; default -> -1; };
    }

    /** Calls only move forward; QUEUED ⇄ OFFERED both ways for incoming calls (8.1). */
    public static boolean canMove(Direction dir, CallStatus from, CallStatus to) {
        if (from == to) return false;
        if (from == null) return true;
        if (FINAL_STATUSES.contains(from)) return false;
        int a = rank(dir, from), b = rank(dir, to);
        if (b < 0) return false;
        return b > a || (dir == Direction.INBOUND && a == 0 && b == 0);
    }

    public static int secondsBetween(Long from, Long to) {
        if (from == null || to == null || to < from) return 0;
        return (int) ((to - from) / 1000);
    }

    /** The call's real times for the outcome: answered (or created) to ended. */
    public static long[] callTimes(CcCall c) {
        long start = c.getAnsweredAt() != null ? c.getAnsweredAt() : (c.getCreatedAt() == null ? 0 : c.getCreatedAt());
        long end = c.getEndedAt() != null ? c.getEndedAt() : start;
        return new long[] { start, end };
    }

    // ======================= KPIs (kpisOf) =======================

    public record Contact(String agentId, String taskId, String taskKind, boolean call, boolean reached, Long startedAt, Long endedAt,
                          String disposition, int attemptNumber) {}

    public static Map<String, Object> kpisOf(List<Contact> contacts, List<CcTicket> resolvedTickets, List<Integer> qaTotals) {
        Map<String, Object> k = new LinkedHashMap<>();
        long calls = contacts.stream().filter(Contact::call).count();
        long reached = contacts.stream().filter(c -> c.call() && c.reached()).count();
        long messages = contacts.size() - calls;
        double handle = contacts.stream().filter(c -> c.call() && c.startedAt() != null && c.endedAt() != null)
                .mapToLong(c -> (c.endedAt() - c.startedAt()) / 1000).average().orElse(0);
        Map<String, Boolean> firstTry = new LinkedHashMap<>();
        for (Contact c : contacts) if (c.call() && c.reached() && c.taskId() != null) firstTry.putIfAbsent(c.taskId(), c.attemptNumber() == 1);
        long fcr = firstTry.values().stream().filter(b -> b).count();
        long recovered = contacts.stream().filter(c -> "FAILED_DELIVERY".equals(c.taskKind())
                && Set.of("RESCHEDULED", "CHOSE_PICKUP", "ADDRESS_UPDATED", "CONFIRMED_HOME").contains(c.disposition())).count();
        long resolved = resolvedTickets.size();
        long resolvedOnTime = resolvedTickets.stream().filter(t -> t.getResolvedAt() != null && t.getResolveDueAt() != null && t.getResolvedAt() <= t.getResolveDueAt()).count();
        long respondedOnTime = resolvedTickets.stream().filter(t -> t.getFirstResponseAt() != null && t.getFirstResponseDueAt() != null && t.getFirstResponseAt() <= t.getFirstResponseDueAt()).count();
        List<Integer> csat = resolvedTickets.stream().filter(t -> t.getCsat() != null).map(t -> t.getCsat().getScore()).toList();
        k.put("calls", calls);
        k.put("reached", reached);
        k.put("reachRate", calls == 0 ? null : round1(100.0 * reached / calls));
        k.put("messages", messages);
        k.put("avgHandleSec", calls == 0 ? null : (long) Math.round(handle));
        k.put("firstContactResolutionPct", firstTry.isEmpty() ? null : round1(100.0 * fcr / firstTry.size()));
        k.put("failedDeliveriesRecovered", recovered);
        k.put("ticketsResolved", resolved);
        k.put("resolvedOnTimePct", resolved == 0 ? null : round1(100.0 * resolvedOnTime / resolved));
        k.put("respondedOnTimePct", resolved == 0 ? null : round1(100.0 * respondedOnTime / resolved));
        k.put("csatAvg", csat.isEmpty() ? null : round1(csat.stream().mapToInt(Integer::intValue).average().orElse(0)));
        k.put("qaAvg", qaTotals == null || qaTotals.isEmpty() ? null : round1(qaTotals.stream().mapToInt(Integer::intValue).average().orElse(0)));
        return k;
    }

    // ======================= Helpers =======================

    public static boolean blank(String s) { return s == null || s.isBlank(); }
    public static String nz(String s) { return s == null ? "" : s; }
    public static String str(Object o) { return o == null ? null : o.toString(); }
    public static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    public static String cap(String s) { return s == null || s.isEmpty() ? s : s.charAt(0) + s.substring(1).toLowerCase(Locale.ROOT); }

    public static String money(double v) {
        return v == Math.floor(v) ? String.format("%.0f", v) : String.format("%.2f", v);
    }

    public static String duration(long minutes) {
        if (minutes < 60) return minutes + " min";
        if (minutes < 1440) return (minutes / 60) + " h " + (minutes % 60) + " min";
        return (minutes / 1440) + " d";
    }

    public static Long toLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(o.toString().trim()); } catch (NumberFormatException e) { return null; }
    }

    public static LocalDate parseDate(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return Instant.ofEpochMilli(n.longValue()).atZone(ZONE).toLocalDate();
        String s = o.toString().trim();
        try { return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s); } catch (DateTimeParseException e) {
            Long l = toLong(s);
            return l == null ? null : Instant.ofEpochMilli(l).atZone(ZONE).toLocalDate();
        }
    }

    public static long epochOf(LocalDate d, LocalTime t) {
        return LocalDateTime.of(d, t).atZone(ZONE).toInstant().toEpochMilli();
    }

    public static <E extends Enum<E>> E parseEnum(Class<E> type, String s) {
        if (s == null || s.isBlank()) return null;
        try { return Enum.valueOf(type, s.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return null; }
    }

    public static <T> List<T> listOr(Collection<T> c) {
        return c == null ? List.of() : new ArrayList<>(c);
    }

    /** Stable "random" pick for FOLLOW_UP sampling: the same parcel always gets the same answer. */
    public static boolean inShare(String parcelId, int pct) {
        if (pct >= 100) return true;
        if (pct <= 0 || parcelId == null) return false;
        return Math.floorMod(parcelId.hashCode(), 100) < pct;
    }
}
