package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.utils.PickupRules;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.ParcelSystemLog;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcInteraction;
import shortly.mandmcorp.dev.shortly.model.cc.CcLog;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;

/** Lookup, the customer view, messages and the interaction log (spec 4.3). */
@Service
public class CcCustomerService {

    private final CcCore core;
    private final CcTaskService tasks;
    private final MongoTemplate mongo;

    public CcCustomerService(CcCore core, CcTaskService tasks) {
        this.core = core;
        this.tasks = tasks;
        this.mongo = core.mongo();
    }

    // ---------------- Lookup ----------------

    public record LookupHit(String phone, String name, List<String> parcelIds) {}

    public List<LookupHit> lookup(String q) {
        User me = CcAccess.caller();
        if (q == null || q.trim().length() < 3) throw new FieldValidationException("q", "Type at least 3 characters.");
        String text = q.trim();
        String rx = Pattern.quote(text);
        List<Criteria> or = new ArrayList<>(List.of(Criteria.where("_id").regex("^" + rx, "i"), Criteria.where("receiverName").regex(rx, "i"),
                Criteria.where("senderName").regex(rx, "i")));
        String digits = text.replaceAll("\\D", "");
        if (digits.length() >= 4 && digits.length() == text.replaceAll("[\\s+\\-()]", "").length()) {
            String tail = digits.startsWith("0") ? digits.substring(1) : digits.startsWith("233") ? digits.substring(3) : digits;
            String prx = Pattern.quote(tail);
            or.add(Criteria.where("recieverPhoneNumber").regex(prx));
            or.add(Criteria.where("senderPhoneNumber").regex(prx));
        }
        Criteria c = Criteria.where("companyId").is(me.getCompanyId()).orOperator(or.toArray(new Criteria[0]));
        String station = CcAccess.isManager(me) ? CcAccess.officeOf(me) : null;
        if (station != null) c = c.and("officeId").is(station);
        List<Parcel> found = mongo.find(new Query(c).with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(200), Parcel.class);
        Map<String, LookupHit> byPhone = new LinkedHashMap<>();
        String lower = text.toLowerCase();
        for (Parcel p : found) {
            boolean senderMatch = (p.getSenderName() != null && p.getSenderName().toLowerCase().contains(lower))
                    || (digits.length() >= 4 && p.getSenderPhoneNumber() != null && p.getSenderPhoneNumber().replaceAll("\\D", "").contains(digits.replaceFirst("^0", "")));
            add(byPhone, p.getRecieverPhoneNumber(), p.getReceiverName(), p.getParcelId());
            if (senderMatch) add(byPhone, p.getSenderPhoneNumber(), p.getSenderName(), p.getParcelId());
            if (byPhone.size() >= 15) break;
        }
        return new ArrayList<>(byPhone.values()).subList(0, Math.min(15, byPhone.size()));
    }

    private static void add(Map<String, LookupHit> m, String phone, String name, String parcelId) {
        String p = CcRules.normPhone(phone);
        if (p == null) return;
        LookupHit h = m.computeIfAbsent(p, k -> new LookupHit(k, name, new ArrayList<>()));
        if (!h.parcelIds().contains(parcelId)) h.parcelIds().add(parcelId);
    }

    // ---------------- Customer view ----------------

    public record HistoryLine(long at, String text) {}

    public record ParcelSummary(String parcelId, String role, String status, String officeId, String officeName, String receiverName,
                                String receiverPhone, String senderName, String senderPhone, String address, Double latitude, Double longitude,
                                boolean homeDelivery, boolean hasCalled, boolean delivered, boolean pickedUp, String scheduledDeliveryDate,
                                String riderName, Double codAmount, double deliveryCost, double storageCost, double inboundCost, double itemCost,
                                String description, Long createdAt, int failedDeliveries, List<HistoryLine> history) {}

    public record Customer360(String phone, String name, List<ParcelSummary> parcels, List<CcInteraction> interactions,
                              List<CcTicket> tickets, List<CcTask> openTasks, List<String> flags) {}

    public Customer360 customer(String phoneRaw) {
        User me = CcAccess.caller();
        String phone = CcRules.normPhone(phoneRaw);
        if (phone == null) throw new FieldValidationException("phone", "Enter a phone number.");
        long now = System.currentTimeMillis();
        mongo.insert(CcLog.builder().companyId(me.getCompanyId()).action("CUSTOMER_VIEW").subject(phone).userId(me.getUserId())
                .userName(me.getName()).at(now).build());
        List<String> variants = CcRules.phoneVariants(phone);
        Criteria pc = Criteria.where("companyId").is(me.getCompanyId()).orOperator(Criteria.where("recieverPhoneNumber").in(variants),
                Criteria.where("senderPhoneNumber").in(variants));
        if (CcAccess.isManager(me)) pc = pc.and("officeId").is(CcAccess.officeOf(me));
        List<Parcel> parcels = mongo.find(new Query(pc).with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(50), Parcel.class);
        List<ParcelSummary> summaries = new ArrayList<>();
        String name = null;
        Map<String, String> officeNames = new LinkedHashMap<>();
        for (Parcel p : parcels) {
            boolean receiver = variants.contains(p.getRecieverPhoneNumber()) || Objects.equals(CcRules.normPhone(p.getRecieverPhoneNumber()), phone);
            if (name == null) name = receiver ? p.getReceiverName() : p.getSenderName();
            String on = officeNames.computeIfAbsent(String.valueOf(p.getOfficeId()), k -> core.officeName(p.getOfficeId()));
            summaries.add(summary(p, receiver ? "RECEIVER" : "SENDER", on));
        }
        Criteria ic = Criteria.where("companyId").is(me.getCompanyId()).and("phone").is(phone);
        if (CcAccess.isManager(me)) ic = ic.and("officeId").is(CcAccess.officeOf(me));
        List<CcInteraction> interactions = mongo.find(new Query(ic).with(Sort.by(Sort.Direction.DESC, "startedAt")).limit(100), CcInteraction.class);
        List<CcTicket> tickets = mongo.find(new Query(ic).with(Sort.by(Sort.Direction.DESC, "openedAt")).limit(50), CcTicket.class);
        tickets.forEach(t -> t.setSlaState(CcRules.slaState(t, now)));
        List<CcTask> open = tasks.openForPhone(me.getCompanyId(), phone);
        if (CcAccess.isManager(me)) open = open.stream().filter(t -> Objects.equals(t.getOfficeId(), CcAccess.officeOf(me))).toList();
        if (name == null) name = interactions.stream().map(CcInteraction::getCustomerName).filter(Objects::nonNull).findFirst().orElse(null);
        return new Customer360(phone, name, summaries, interactions, tickets, open, flags(me.getCompanyId(), phone, parcels, tickets, now));
    }

    private List<String> flags(String companyId, String phone, List<Parcel> parcels, List<CcTicket> tickets, long now) {
        List<String> f = new ArrayList<>();
        int failed = parcels.stream().mapToInt(Parcel::getReturnCount).sum();
        if (failed > 0) f.add(failed + (failed == 1 ? " failed delivery" : " failed deliveries"));
        long complaints = tickets.stream().filter(t -> t.getOpenedAt() != null && t.getOpenedAt() > now - 30 * CcRules.DAY).count();
        if (complaints >= 2) f.add(complaints + " complaints in 30 days");
        long missed = mongo.count(new Query(Criteria.where("companyId").is(companyId).and("customerPhone").is(phone)
                .and("direction").is(Direction.INBOUND).and("status").in(CallStatus.MISSED, CallStatus.AFTER_HOURS)
                .and("createdAt").gt(now - 7 * CcRules.DAY)), CcCall.class);
        if (missed >= 2) f.add(missed + " missed calls this week");
        double cod = parcels.stream().filter(p -> !p.isDelivered() && !PickupRules.collectedAtCounter(p)).map(CcTaskService::codOf)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue).sum();
        if (cod > 0) f.add("GHS " + CcRules.money(cod) + " to collect on delivery");
        if (parcels.size() >= 5) f.add("Regular customer");
        return f;
    }

    ParcelSummary summary(Parcel p, String role, String officeName) {
        return new ParcelSummary(p.getParcelId(), role, status(p), p.getOfficeId(), officeName, p.getReceiverName(),
                CcRules.normPhone(p.getRecieverPhoneNumber()), p.getSenderName(), CcRules.normPhone(p.getSenderPhoneNumber()),
                p.getReceiverAddress(), p.getReceiverLatitude(), p.getReceiverLongitude(), p.isHomeDelivery(), p.isHasCalled(),
                p.isDelivered(), p.isPickedUp(), p.getScheduledDeliveryDate(), p.getRiderInfo() == null ? p.getDriverName() : p.getRiderInfo().getRiderName(),
                CcTaskService.codOf(p), p.getDeliveryCost(), p.getStorageCost(), p.getInboundCost(), p.getItemCost(),
                p.getParcelDescription(), p.getCreatedAt(), p.getReturnCount(), history(p));
    }

    static String status(Parcel p) {
        if (p.isDelivered()) return "DELIVERED";
        if (PickupRules.collectedAtCounter(p)) return "COLLECTED";
        if (p.getParcelStatus() != null && p.getParcelStatus().name().equals("REVERSED")) return "REVERSED";
        if (p.getActiveAssignmentId() != null || p.isParcelAssigned()) return "OUT_FOR_DELIVERY";
        if (p.getReturnCount() > 0) return "DELIVERY_FAILED";
        return "AT_STATION";
    }

    /** Built from the parcel, its rider assignments and the pickup log (there is no status history collection). */
    private List<HistoryLine> history(Parcel p) {
        List<HistoryLine> h = new ArrayList<>();
        if (p.getCreatedAt() != null) h.add(new HistoryLine(p.getCreatedAt(), "Registered" + (p.getRegisteredByName() == null ? "" : " by " + p.getRegisteredByName())));
        List<DeliveryAssignments> as = mongo.find(new Query(Criteria.where("parcels.parcelId").is(p.getParcelId())).limit(20), DeliveryAssignments.class);
        for (DeliveryAssignments a : as) {
            String rider = a.getRiderInfo() == null ? "a rider" : a.getRiderInfo().getRiderName();
            if (a.getAssignedAt() > 0) h.add(new HistoryLine(a.getAssignedAt(), "Given to " + rider));
            ParcelInfo pi = a.getParcels() == null ? null : a.getParcels().stream().filter(x -> p.getParcelId().equals(x.getParcelId())).findFirst().orElse(null);
            if (pi == null) continue;
            long at = pi.getCompletedAt() != null ? pi.getCompletedAt() : a.getCompletedAt();
            if (pi.isDelivered() && at > 0) h.add(new HistoryLine(at, "Delivered by " + rider));
            if (pi.isReturned()) h.add(new HistoryLine(at > 0 ? at : a.getAssignedAt(), "Not delivered" + (a.getReturnReason() == null ? "" : ": " + a.getReturnReason())));
        }
        ParcelSystemLog pick = mongo.findOne(new Query(Criteria.where("parcelId").is(p.getParcelId())), ParcelSystemLog.class);
        if (pick != null && pick.getCreatedAt() != null) h.add(new HistoryLine(pick.getCreatedAt(), "Collected at the station"
                + (pick.getWhoPickedUpName() == null ? "" : " by " + pick.getWhoPickedUpName())));
        h.sort(Comparator.comparingLong(HistoryLine::at));
        return h;
    }

    // ---------------- Messages ----------------

    public record MessageInput(String phone, String channel, String body, String parcelId, String ticketId, String taskId, String templateId) {}

    public CcInteraction message(MessageInput in) {
        User me = CcAccess.caller();
        if (in == null) throw new FieldValidationException("body", "Write the message.");
        java.util.Map<String, String> p = new LinkedHashMap<>();
        if (!CcRules.validGhanaPhone(in.phone())) p.put("phone", "Enter a valid Ghana phone number.");
        Channel ch = CcRules.parseEnum(Channel.class, in.channel());
        if (ch == null) ch = Channel.SMS;
        if (ch == Channel.CALL) p.put("channel", "Choose SMS or WhatsApp.");
        if (CcRules.blank(in.body())) p.put("body", "Write the message.");
        else if (CcRules.hasPlaceholder(in.body())) p.put("body", "Fill in every {{field}} before sending.");
        else if (in.body().length() > 640) p.put("body", "Keep it under 640 characters.");
        if (!p.isEmpty()) throw new FieldValidationException(p);
        if (ch == Channel.WHATSAPP) throw CcAccess.conflict("WhatsApp isn't connected yet. Send it by SMS.");
        String office = CcAccess.officeOf(me);
        String name = null;
        if (!CcRules.blank(in.parcelId())) {
            Parcel parcel = core.parcel(in.parcelId());
            if (parcel == null || !Objects.equals(parcel.getCompanyId(), me.getCompanyId())) throw new FieldValidationException("parcelId", "Parcel not found.");
            office = parcel.getOfficeId();
            name = parcel.getReceiverName();
        }
        long now = System.currentTimeMillis();
        CcInteraction i = mongo.insert(CcInteraction.builder().companyId(me.getCompanyId()).direction(Direction.OUTBOUND).channel(ch)
                .taskId(blankToNull(in.taskId())).ticketId(blankToNull(in.ticketId())).parcelId(blankToNull(in.parcelId()))
                .phone(CcRules.normPhone(in.phone())).customerName(name).officeId(office).agentId(me.getUserId()).agentName(me.getName())
                .startedAt(now).endedAt(now).messageBody(in.body().trim()).templateId(blankToNull(in.templateId())).reached(false).build());
        core.send(in.phone(), in.body().trim());
        return i;
    }

    // ---------------- Interaction log ----------------

    public List<CcInteraction> interactions(String agentId, Long from, Long to, Boolean reached, Boolean reviewed, String officeId) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        Criteria c = Criteria.where("companyId").is(me.getCompanyId());
        if (CcAccess.isAgent(me)) c = c.and("agentId").is(me.getUserId());
        else {
            String station = CcAccess.stationFilter(me, officeId, s.isAgentsAllStations());
            if (station != null) c = c.and("officeId").is(station);
            if (!CcRules.blank(agentId)) c = c.and("agentId").is(agentId);
        }
        if (from != null || to != null) {
            Criteria t = Criteria.where("startedAt");
            if (from != null) t = t.gte(from);
            if (to != null) t = t.lt(to);
            c = c.andOperator(t);
        }
        if (reached != null) c = c.and("reached").is(reached);
        if (reviewed != null) c = c.and("reviewed").is(reviewed);
        return mongo.find(new Query(c).with(Sort.by(Sort.Direction.DESC, "startedAt")).limit(500), CcInteraction.class);
    }

    static String blankToNull(String s) {
        return CcRules.blank(s) ? null : s.trim();
    }

    static Set<String> set(String... s) {
        return new LinkedHashSet<>(List.of(s));
    }
}
