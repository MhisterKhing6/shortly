package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentMode;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.HangupBy;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.OfferResult;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcLog;
import shortly.mandmcorp.dev.shortly.model.cc.CcPhoneLine;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.CcAccess;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;
import shortly.mandmcorp.dev.shortly.service.cc.CcRules;

/** Agent-side calls (telephony spec 6.1): token, device, outgoing calls, call controls, call records and audio. */
@Service
@Slf4j
public class CcCallService {

    static final String NOT_ON = "Calls through the system aren't switched on.";
    static final String DOWN = "Calls through the system aren't working right now. Call from your phone and record the outcome.";
    static final int TOKEN_SECONDS = 3600;

    private final CcCore core;
    private final MongoTemplate mongo;
    private final CcTelephony telephony;
    private final CcPhoneLineService lines;
    private final CcCallStatsService stats;
    private final CcCallLinker linker;
    private final CcRouting routing;
    private final CcRecordingStore store;

    public CcCallService(CcCore core, CcTelephony telephony, CcPhoneLineService lines, CcCallStatsService stats,
                         CcCallLinker linker, CcRouting routing, CcRecordingStore store) {
        this.core = core;
        this.mongo = core.mongo();
        this.telephony = telephony;
        this.lines = lines;
        this.stats = stats;
        this.linker = linker;
        this.routing = routing;
        this.store = store;
    }

    // ---------------- Token and device ----------------

    public Map<String, Object> token() {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        if (!s.isTelephonyEnabled()) throw CcAccess.conflict(NOT_ON);
        TelephonyProvider p = providerOrDown(me, s);
        CcAgent agent = core.agent(me);
        CcPhoneLine line = CcRules.pickOutboundLine(lines.stationLines(me.getCompanyId(), agent.getOfficeId()), null);
        TelephonyProvider.ClientToken t;
        try {
            t = p.clientToken(identity(me.getUserId()), line == null ? null : line.getNumber(), TOKEN_SECONDS);
        } catch (ProviderDown e) {
            throw down(me, e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", p.name());
        out.put("token", t.token());
        out.put("identity", identity(me.getUserId()));
        out.put("expiresAt", t.expiresAt());
        out.put("iceServers", t.iceServers());
        return out;
    }

    public static String identity(String userId) {
        return "agent-" + userId;
    }

    public record DeviceInput(String mode, String phone) {}

    public CcAgent.Device device(DeviceInput in) {
        User me = CcAccess.caller();
        CcAgent agent = core.agent(me);
        AgentMode mode = CcRules.parseEnum(AgentMode.class, in == null ? null : in.mode());
        if (mode == null) throw new FieldValidationException("mode", "Choose browser or phone.");
        String phone = null;
        if (mode == AgentMode.PHONE) {
            if (!CcRules.validGhanaPhone(in.phone())) throw new FieldValidationException("phone", "Enter a Ghana mobile number, like 024 123 4567.");
            phone = CcRules.e164(in.phone());
        }
        if (agent.getCurrentCallId() != null || agent.getOfferedCallId() != null)
            throw CcAccess.conflict("Finish your call before changing how you take calls.");
        CcAgent.Device d = CcAgent.Device.builder().mode(mode).phone(phone).build();
        mongo.updateFirst(new Query(Criteria.where("_id").is(agent.getAgentId())), new Update().set("device", d), CcAgent.class);
        return d;
    }

    // ---------------- Outgoing ----------------

    public record OutboundInput(String phone, String taskId, String ticketId, String parcelId, String customerName) {}

    public Map<String, Object> outbound(OutboundInput in) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        if (!s.isTelephonyEnabled()) throw CcAccess.conflict(NOT_ON);
        TelephonyProvider p = providerOrDown(me, s);
        CcAgent agent = core.agent(me);
        if (agent.getCurrentCallId() != null && !linker.outcomeDue(agent.getAgentId())) throw CcAccess.conflict("You're already on a call.");
        if (linker.outcomeDue(agent.getAgentId())) throw CcAccess.conflict("Save the outcome of your last call first.");
        if (agent.getOfferedCallId() != null) throw CcAccess.conflict("A call is ringing for you. Answer or decline it first.");
        long now = System.currentTimeMillis();
        String hours = CcRules.callingHoursProblems(s, now);
        if (hours != null) throw CcAccess.conflict(hours);

        CcTask task = null;
        CcTicket ticket = null;
        String phone = in == null ? null : in.phone();
        if (in != null && in.taskId() != null) {
            task = mongo.findById(in.taskId(), CcTask.class);
            if (task == null) throw CcAccess.notFound("Task not found");
            CcAccess.requireCompany(me, task.getCompanyId(), "Task");
            if (task.getStatus() != TaskStatus.OPEN) throw CcAccess.conflict("This task is finished.");
            if (task.getClaimedById() != null && !task.getClaimedById().equals(me.getUserId()))
                throw CcAccess.conflict(task.getClaimedByName() + " is working on this.");
            if (CcRules.blank(phone)) phone = task.getPhone();
        }
        if (in != null && in.ticketId() != null) {
            ticket = mongo.findById(in.ticketId(), CcTicket.class);
            if (ticket == null) throw CcAccess.notFound("Ticket not found");
            CcAccess.requireCompany(me, ticket.getCompanyId(), "Ticket");
            if (CcRules.blank(phone)) phone = ticket.getPhone();
        }
        if (CcRules.blank(phone)) throw new FieldValidationException("phone", "Enter the number to call.");
        String to;
        if (CcRules.validGhanaPhone(phone)) to = CcRules.e164(phone);
        else if (s.isAllowInternational() && phone.trim().matches("^\\+[1-9]\\d{7,14}$")) to = phone.trim();
        else throw new FieldValidationException("phone", s.isAllowInternational() ? "Enter a full number, like +233 24 123 4567." : "Only Ghana numbers can be called.");
        if (s.getDailySpendCap() != null && stats.spentToday(me.getCompanyId()) >= s.getDailySpendCap())
            throw CcAccess.conflict("Today's call budget is used up. Ask an admin.");

        String office = agent.getOfficeId();
        if (task != null && task.getOfficeId() != null) office = task.getOfficeId();
        CcPhoneLine line = CcRules.pickOutboundLine(lines.stationLines(me.getCompanyId(), office), null);
        if (line == null && !Objects.equals(office, agent.getOfficeId()))
            line = CcRules.pickOutboundLine(lines.stationLines(me.getCompanyId(), agent.getOfficeId()), null);
        if (line == null) throw CcAccess.conflict("This station has no number for outgoing calls. Ask HQ to add one.");

        AgentMode mode = agent.getDevice() == null || agent.getDevice().getMode() == null ? AgentMode.BROWSER : agent.getDevice().getMode();
        if (mode == AgentMode.PHONE && (agent.getDevice().getPhone() == null))
            throw CcAccess.conflict("Add the phone you take calls on first.");
        CcCall call = CcCall.builder().companyId(me.getCompanyId()).provider(p.name()).direction(Direction.OUTBOUND).status(CallStatus.INITIATED)
                .officeId(line.getOfficeId()).officeName(line.getOfficeName()).lineId(line.getId()).lineLabel(line.getLabel())
                .fromNumber(line.getNumber()).toNumber(to).customerPhone(to).agentId(me.getUserId()).agentName(me.getName()).agentMode(mode)
                .taskId(task == null ? null : task.getId()).taskKind(task == null ? null : task.getKind().name())
                .ticketId(ticket != null ? ticket.getId() : task == null ? null : task.getTicketId()).ticketRef(ticket == null ? null : ticket.getRef())
                .parcelId(in.parcelId() != null ? in.parcelId() : task == null ? null : task.getParcelId())
                .customerName(in.customerName() != null ? in.customerName() : task != null ? task.getCustomerName() : ticket != null ? ticket.getCustomerName() : null)
                .recordingConsent(s.isRecordingEnabled() ? null : Boolean.FALSE)
                .createdAt(now).updatedAt(now).build();
        // Hold the agent first so two clicks can't start two calls.
        CcAgent held = mongo.findAndModify(new Query(Criteria.where("_id").is(agent.getAgentId()).and("currentCallId").is(null).and("offeredCallId").is(null)),
                new Update().set("currentCallId", "pending"), FindAndModifyOptions.options().returnNew(true), CcAgent.class);
        if (held == null) throw CcAccess.conflict("You're already on a call.");
        call = mongo.insert(call);
        if (task != null) mongo.updateFirst(new Query(Criteria.where("_id").is(task.getId())), new Update().set("callId", call.getId()), CcTask.class);
        core.setStatus(agent.getAgentId(), AgentStatus.ON_CALL, null, me.getName(), new Update().set("currentCallId", call.getId())
                .set("currentTaskId", task == null ? null : task.getId()));
        if (mode == AgentMode.PHONE) {
            try {
                String leg = p.ringAgentPhone(call, line.getNumber(), agent.getDevice().getPhone());
                call.setProviderCallId(leg);
                call.setStatus(CallStatus.RINGING);
                call.setRingingAt(System.currentTimeMillis());
                mongo.save(call);
            } catch (ProviderDown e) {
                failStart(call, agent.getAgentId(), me.getName());
                throw down(me, e);
            }
        }
        publish(call);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("call", call);
        out.put("mode", mode);
        // Browser mode: the calling kit dials this value; our voice address looks the call up by it.
        if (mode == AgentMode.BROWSER) out.put("dial", call.getId());
        return out;
    }

    private void failStart(CcCall call, String agentId, String byName) {
        mongo.updateFirst(new Query(Criteria.where("_id").is(call.getId())), new Update().set("status", CallStatus.FAILED)
                .set("endedAt", System.currentTimeMillis()).set("endReason", "Provider unavailable").set("interactionId", "none"), CcCall.class);
        core.setStatus(agentId, AgentStatus.AVAILABLE, null, byName, new Update().unset("currentCallId"));
    }

    // ---------------- Controls ----------------

    public CcCall hangup(String id) {
        User me = CcAccess.caller();
        CcCall c = mine(me, id, true);
        if (CcRules.FINAL_STATUSES.contains(c.getStatus())) return c;
        boolean done = telephony.provider(core.settings(c.getCompanyId())).hangup(c);
        if (!done && c.getProviderCallId() == null && (c.getStatus() == CallStatus.INITIATED || c.getStatus() == CallStatus.RINGING)) {
            // The provider never saw the call (the browser didn't dial): end it here.
            long now = System.currentTimeMillis();
            CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(c.getId()).and("status").in(CallStatus.INITIATED, CallStatus.RINGING)),
                    new Update().set("status", CallStatus.CANCELLED).set("endedAt", now).set("hangupBy", HangupBy.AGENT).set("updatedAt", now),
                    FindAndModifyOptions.options().returnNew(true), CcCall.class);
            if (after != null) {
                if (after.getAgentId() != null) core.setStatus(after.getAgentId(), AgentStatus.WRAP_UP, null, me.getName(), null);
                publish(after);
                return after;
            }
        } else if (done) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(c.getId()).and("hangupBy").is(null)),
                    new Update().set("hangupBy", HangupBy.AGENT), CcCall.class);
        } else {
            // The calling kit ends the call; note who did it for the record.
            mongo.updateFirst(new Query(Criteria.where("_id").is(c.getId()).and("hangupBy").is(null)),
                    new Update().set("hangupBy", HangupBy.AGENT), CcCall.class);
        }
        return mongo.findById(c.getId(), CcCall.class);
    }

    public CcCall hold(String id, boolean on) {
        User me = CcAccess.caller();
        CcCall c = mine(me, id, false);
        if (c.getAgentMode() == AgentMode.PHONE) throw CcAccess.conflict("Hold isn't available when taking calls on your phone.");
        if (c.getStatus() != CallStatus.IN_PROGRESS) throw CcAccess.conflict("The call isn't connected.");
        if (c.isOnHold() == on) return c;
        telephony.provider(core.settings(c.getCompanyId())).hold(c, on); // the calling kit holds the audio itself
        long now = System.currentTimeMillis();
        Update u = new Update().set("onHold", on).set("updatedAt", now);
        if (on) u.set("holdStartedAt", now);
        else {
            u.unset("holdStartedAt");
            if (c.getHoldStartedAt() != null) u.inc("holdSeconds", (int) ((now - c.getHoldStartedAt()) / 1000));
        }
        CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(id).and("onHold").is(!on)), u,
                FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (after != null) publish(after);
        return after == null ? mongo.findById(id, CcCall.class) : after;
    }

    /** Browser mode: what the calling kit dials to pick up the call ringing for this agent. */
    public Map<String, Object> accept(String id) {
        User me = CcAccess.caller();
        CcCall c = get(me, id);
        if (c.getStatus() != CallStatus.OFFERED || !me.getUserId().equals(c.getOfferedTo())) throw CcAccess.conflict("This call isn't ringing for you any more.");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("call", c);
        out.put("dial", c.getId());
        return out;
    }

    public CcCall decline(String id) {
        User me = CcAccess.caller();
        CcCall c = get(me, id);
        if (!me.getUserId().equals(c.getOfferedTo())) throw CcAccess.conflict("This call isn't ringing for you any more.");
        mongo.updateFirst(new Query(Criteria.where("_id").is(me.getUserId())), new Update().set("missedOffersInRow", 0), CcAgent.class);
        return routing.endOffer(id, me.getUserId(), OfferResult.DECLINED, true);
    }

    /** The customer asked not to be recorded. */
    public CcCall stopRecording(String id) {
        User me = CcAccess.caller();
        CcCall c = mine(me, id, false);
        boolean stopped = telephony.provider(core.settings(c.getCompanyId())).stopRecording(c);
        CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(id)),
                new Update().set("recordingConsent", false).set("updatedAt", System.currentTimeMillis()),
                FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (!stopped) log.info("Provider can't stop recording mid-call; call {} won't be kept.", id);
        if (after != null && after.getRecordingKey() != null) {
            store.delete(after.getRecordingKey());
            mongo.updateFirst(new Query(Criteria.where("_id").is(id)), new Update().unset("recordingKey").set("recordingAvailable", false), CcCall.class);
        }
        publish(after);
        return after;
    }

    public Map<String, Object> digits(String id, String digits) {
        User me = CcAccess.caller();
        CcCall c = mine(me, id, false);
        if (digits == null || !digits.matches("^[0-9*#]{1,20}$")) throw new FieldValidationException("digits", "Use 0–9, * and #.");
        if (c.getStatus() != CallStatus.IN_PROGRESS) throw CcAccess.conflict("The call isn't connected.");
        boolean sent = telephony.provider(core.settings(c.getCompanyId())).sendDigits(c, digits);
        // false: the browser kit sends the tones itself (Africa's Talking has no API for it).
        return Map.of("sent", sent);
    }

    // ---------------- Records ----------------

    public List<CcCall> list(Long from, Long to, String agentId, String direction, String status, String officeId, String phone) {
        User me = CcAccess.caller();
        Criteria c = Criteria.where("companyId").is(me.getCompanyId());
        if (CcAccess.isAgent(me)) c = c.and("agentId").is(me.getUserId());
        else {
            String station = CcAccess.stationFilter(me, officeId, false);
            if (station != null) c = c.and("officeId").is(station);
            if (agentId != null) c = c.and("agentId").is(agentId);
        }
        if (from != null || to != null) {
            Criteria t = Criteria.where("createdAt");
            if (from != null) t = t.gte(from);
            if (to != null) t = t.lt(to);
            c = new Criteria().andOperator(c, t);
        }
        Direction d = CcRules.parseEnum(Direction.class, direction);
        if (d != null) c = c.and("direction").is(d);
        CallStatus st = CcRules.parseEnum(CallStatus.class, status);
        if (st != null) c = c.and("status").is(st);
        if (!CcRules.blank(phone)) c = c.and("customerPhone").in(CcRules.phoneVariants(phone));
        return mongo.find(new Query(c).with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(200), CcCall.class);
    }

    public CcCall get(String id) {
        return get(CcAccess.caller(), id);
    }

    public List<CcCall> live() {
        User me = CcAccess.supervisor();
        Criteria c = Criteria.where("companyId").is(me.getCompanyId()).and("status").in(CcRules.LIVE_STATUSES);
        String station = CcAccess.stationFilter(me, null, false);
        if (station != null) c = c.and("officeId").is(station);
        return mongo.find(new Query(c).with(Sort.by("createdAt")), CcCall.class);
    }

    public record Audio(java.io.InputStream body, Long length) {}

    /** Recording or voicemail audio, streamed from our storage; every play is logged. */
    public Audio audio(String id, boolean voicemail) {
        User me = CcAccess.caller();
        CcCall c = get(me, id);
        String key = voicemail ? c.getVoicemailKey() : c.getRecordingKey();
        if (key == null) throw CcAccess.notFound(voicemail ? "No voicemail on this call" : "No recording for this call");
        var in = store.get(key);
        if (in == null) throw CcAccess.notFound(voicemail ? "No voicemail on this call" : "No recording for this call");
        mongo.insert(CcLog.builder().companyId(me.getCompanyId()).action(voicemail ? "VOICEMAIL_PLAY" : "RECORDING_PLAY").userId(me.getUserId())
                .userName(me.getName()).subject(c.getId()).at(System.currentTimeMillis()).build());
        return new Audio(in, in.response().contentLength());
    }

    // ---------------- Helpers ----------------

    private CcCall get(User me, String id) {
        CcCall c = mongo.findById(id, CcCall.class);
        if (c == null) throw CcAccess.notFound("Call not found");
        CcAccess.requireCompany(me, c.getCompanyId(), "Call");
        if (CcAccess.isAgent(me)) {
            boolean mine = me.getUserId().equals(c.getAgentId()) || me.getUserId().equals(c.getOfferedTo());
            if (!mine) throw CcAccess.forbidden("That call isn't yours.");
        } else if (CcAccess.isManager(me)) {
            CcAccess.requireStation(me, c.getOfficeId());
        }
        return c;
    }

    private CcCall mine(User me, String id, boolean supervisorMay) {
        CcCall c = get(me, id);
        boolean mine = me.getUserId().equals(c.getAgentId());
        if (!mine && !(supervisorMay && CcAccess.isSupervisor(me))) throw CcAccess.forbidden("That call isn't yours.");
        return c;
    }

    private TelephonyProvider providerOrDown(User me, CcSettings s) {
        TelephonyProvider p = telephony.provider(s);
        if (!telephony.ready(p)) throw down(me, new ProviderDown("Provider isn't configured"));
        return p;
    }

    private ResponseStatusException down(User me, ProviderDown e) {
        log.warn("Telephony unavailable for company {}: {}", me.getCompanyId(), e.getMessage());
        alertAdmins(me.getCompanyId());
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN);
    }

    private final Map<String, Long> lastAlert = new java.util.concurrent.ConcurrentHashMap<>();

    /** Tells HQ once an hour at most. */
    void alertAdmins(String companyId) {
        long now = System.currentTimeMillis();
        String key = CcCore.key(companyId);
        Long last = lastAlert.get(key);
        if (last != null && now - last < CcRules.HOUR) return;
        lastAlert.put(key, now);
        core.tellStaff(core.supervisorsToTell(companyId, null), "ParcelFlow: calls through the system aren't working. Agents are calling from their phones. Check the phone provider.");
    }

    void publish(CcCall c) {
        if (c == null) return;
        core.afterCommit(() -> core.events().callUpdated(c.getCompanyId(), c.getOfficeId(), c.getAgentId(), c));
    }
}
