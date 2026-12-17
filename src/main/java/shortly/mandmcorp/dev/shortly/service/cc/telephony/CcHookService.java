package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.io.InputStream;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.HangupBy;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.OfferResult;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcPhoneLine;
import shortly.mandmcorp.dev.shortly.model.cc.CcProviderEvent;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;
import shortly.mandmcorp.dev.shortly.service.cc.CcRules;
import shortly.mandmcorp.dev.shortly.service.cc.CcTaskService;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.TelephonyProvider.InboundStep;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.TelephonyProvider.ProviderEvent;

/**
 * Provider notifications (telephony spec 4, 5, 8.3): what a call hears next, call state, recordings and voicemail.
 * Every notification is logged once (repeats of a final notification are ignored); state only moves forward.
 */
@Service
@Slf4j
public class CcHookService {

    public record HookResult(String body, String contentType) {}

    private final CcCore core;
    private final MongoTemplate mongo;
    private final CcTelephony telephony;
    private final CcPhoneLineService lines;
    private final CcRouting routing;
    private final CcTaskService tasks;
    private final CcRecordingStore store;

    public CcHookService(CcCore core, CcTelephony telephony, CcPhoneLineService lines, CcRouting routing, CcTaskService tasks,
                         CcRecordingStore store) {
        this.core = core;
        this.mongo = core.mongo();
        this.telephony = telephony;
        this.lines = lines;
        this.routing = routing;
        this.tasks = tasks;
        this.store = store;
    }

    public HookResult handle(TelephonyProvider p, String kind, Map<String, String> params) {
        ProviderEvent ev = p.parse(params);
        String callId = params.getOrDefault("callId", ev.callId());
        boolean first = log(p, kind, callId, ev, params);
        try {
            return switch (kind) {
                case "voice", "status" -> voice(p, ev, first);
                case "digits" -> digits(p, params.get("callId"), params.get("step"), ev.digits());
                case "recording" -> recording(params.get("callId"), params.getOrDefault("type", "call"), ev.recordingUrl(), p);
                default -> new HookResult(p.ok(), p.contentType());
            };
        } catch (RuntimeException e) {
            log.warn("Telephony notification {} failed: {}", kind, e.toString());
            return new HookResult(p.ok(), p.contentType());
        }
    }

    /** False when we've seen this exact notification before. */
    private boolean log(TelephonyProvider p, String kind, String callId, ProviderEvent ev, Map<String, String> params) {
        String id = ev.eventId() == null ? p.name() + "|" + kind + "|" + callId + "|" + System.nanoTime() : ev.eventId() + "|" + kind;
        try {
            mongo.insert(CcProviderEvent.builder().providerEventId(id).provider(p.name()).kind(kind).callId(callId)
                    .receivedAt(new Date()).params(new HashMap<>(params)).build());
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    // ---------------- Voice: instructions and state ----------------

    private HookResult voice(TelephonyProvider p, ProviderEvent ev, boolean first) {
        String ok = p.ok();
        CcCall call = find(ev);
        if (call == null) {
            if (ev.inbound() && ev.active() && !ev.fromClient()) return xml(p, newInbound(p, ev));
            if (ev.active()) return xml(p, p.reject());
            return xml(p, ok);
        }
        if (!ev.active()) {
            if (first) ended(call, ev);
            return xml(p, ok);
        }
        if (call.getDirection() == Direction.OUTBOUND) return xml(p, outboundActive(p, call, ev));
        return xml(p, inboundActive(p, call, ev));
    }

    private CcCall find(ProviderEvent ev) {
        if (ev.callId() != null) {
            CcCall c = mongo.findById(ev.callId(), CcCall.class);
            if (c != null) return c;
        }
        if (ev.providerCallId() == null) return null;
        return mongo.findOne(new Query(new Criteria().orOperator(Criteria.where("providerCallId").is(ev.providerCallId()),
                Criteria.where("providerLegIds").is(ev.providerCallId()))), CcCall.class);
    }

    private String outboundActive(TelephonyProvider p, CcCall call, ProviderEvent ev) {
        CcSettings s = core.settings(call.getCompanyId());
        if (ev.fromClient() && ev.clientIdentity() != null && !ev.clientIdentity().equals(CcCallService.identity(call.getAgentId()))) return p.reject();
        long now = System.currentTimeMillis();
        if (call.getStatus() == CallStatus.INITIATED || call.getStatus() == CallStatus.RINGING) {
            Update u = new Update().set("updatedAt", now);
            if (call.getProviderCallId() == null) u.set("providerCallId", ev.providerCallId());
            else if (!call.getProviderCallId().equals(ev.providerCallId())) u.addToSet("providerLegIds", ev.providerCallId());
            if (ev.answered() && CcRules.canMove(Direction.OUTBOUND, call.getStatus(), CallStatus.IN_PROGRESS)) {
                u.set("status", CallStatus.IN_PROGRESS).set("answeredAt", now);
            } else if (call.getStatus() == CallStatus.INITIATED) {
                u.set("status", CallStatus.RINGING).set("ringingAt", now);
            }
            CcCall after = update(call.getId(), u);
            publish(after);
            if (ev.answered()) return p.ok();
            boolean record = s.isRecordingEnabled() && !Boolean.FALSE.equals(call.getRecordingConsent());
            return p.answerOutbound(after, record, record ? s.getRecordingNotice() : null, s.getRingTimeoutSeconds());
        }
        if (ev.answered() && call.getAnsweredAt() == null && CcRules.canMove(Direction.OUTBOUND, call.getStatus(), CallStatus.IN_PROGRESS)) {
            publish(update(call.getId(), new Update().set("status", CallStatus.IN_PROGRESS).set("answeredAt", now).set("updatedAt", now)));
        }
        return p.ok();
    }

    private String inboundActive(TelephonyProvider p, CcCall call, ProviderEvent ev) {
        boolean customerLeg = Objects.equals(call.getProviderCallId(), ev.providerCallId());
        if (customerLeg) {
            // A repeat request for the caller's instructions: carry on from where the call is.
            if (call.getStatus() == CallStatus.QUEUED || call.getStatus() == CallStatus.OFFERED) {
                return p.answerInbound(call, new InboundStep(InboundStep.Kind.QUEUE, null, null, null, telephony.holdMusic(), 0));
            }
            return p.ok();
        }
        // The agent's leg: their browser dialled the call id, or their phone answered our ring.
        String agentId = call.getOfferedTo();
        if (agentId == null || call.getStatus() != CallStatus.OFFERED) return p.reject();
        if (ev.fromClient() && ev.clientIdentity() != null && !ev.clientIdentity().equals(CcCallService.identity(agentId))) return p.reject();
        long now = System.currentTimeMillis();
        int idx = CcRouting.lastOfferIndex(call, agentId);
        CcAgent agent = mongo.findById(agentId, CcAgent.class);
        Update u = new Update().set("status", CallStatus.IN_PROGRESS).set("answeredAt", now).set("agentId", agentId)
                .set("agentName", agent == null ? null : agent.getName()).unset("offeredTo").unset("offerExpiresAt")
                .set("waitSeconds", CcRules.secondsBetween(call.getQueuedAt() != null ? call.getQueuedAt() : call.getCreatedAt(), now))
                .addToSet("providerLegIds", ev.providerCallId()).set("updatedAt", now);
        if (idx >= 0) u.set("offers." + idx + ".result", OfferResult.ANSWERED);
        CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(call.getId()).and("status").is(CallStatus.OFFERED).and("offeredTo").is(agentId)),
                u, FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (after == null) return p.reject();
        core.setStatus(agentId, AgentStatus.ON_CALL, null, CcCore.SYSTEM_NAME, new Update().set("currentCallId", after.getId())
                .unset("offeredCallId").set("missedOffersInRow", 0));
        closeMissedCallbacks(after);
        publish(after);
        return p.connectAgent(after);
    }

    // ---------------- A new incoming call ----------------

    private String newInbound(TelephonyProvider p, ProviderEvent ev) {
        CcPhoneLine line = lines.byNumber(ev.destinationNumber());
        if (line == null || !line.isInboundEnabled()) return p.reject();
        CcSettings s = core.settings(line.getCompanyId());
        if (!s.isTelephonyEnabled()) return p.reject();
        long now = System.currentTimeMillis();
        String phone = ev.callerNumber();
        CcCall call = CcCall.builder().companyId(line.getCompanyId()).provider(p.name()).providerCallId(ev.providerCallId())
                .direction(Direction.INBOUND).status(CallStatus.RINGING).officeId(line.getOfficeId()).officeName(line.getOfficeName())
                .lineId(line.getId()).lineLabel(line.getLabel()).fromNumber(phone).toNumber(line.getNumber()).customerPhone(CcRules.isGhana(phone) ? CcRules.e164(phone) : phone)
                .recordingConsent(s.isRecordingEnabled() ? null : Boolean.FALSE).createdAt(now).ringingAt(now).updatedAt(now).build();
        whoIsCalling(call);
        try {
            call = mongo.insert(call);
        } catch (DuplicateKeyException e) {
            return p.ok();
        }
        if (!CcRules.lineOpen(line, s, now)) {
            long opens = CcRules.lineNextOpening(line, s, now);
            CcCall after = update(call.getId(), new Update().set("status", CallStatus.AFTER_HOURS).set("endReason", "After hours"));
            callback(after, "Called after hours at " + CcRules.hhmm(now), opens, false);
            String say = !CcRules.blank(line.getClosedMessage()) ? line.getClosedMessage()
                    : "Thank you for calling " + nz(line.getOfficeName(), "us") + ". We're closed now and open again at " + CcRules.hhmm(opens)
                    + ". Leave a message after the beep and we'll call you back.";
            return p.answerInbound(after, new InboundStep(InboundStep.Kind.CLOSED_VOICEMAIL, say, null, recordUrl(p, after, "voicemail"), null, 0));
        }
        if (line.isMenuEnabled() || s.isMenuEnabled()) {
            return p.answerInbound(call, new InboundStep(InboundStep.Kind.MENU,
                    "Thank you for calling " + nz(line.getOfficeName(), "us") + ". About a parcel delivery, press 1. To make a complaint, press 2. Or stay on the line.",
                    digitsUrl(p, call, "menu"), null, null, 6));
        }
        return queueOrBusy(p, call, s, true);
    }

    /** The customer's name, parcel and open ticket, from what we already know about the number. */
    private void whoIsCalling(CcCall call) {
        List<CcTask> open = tasks.openForPhone(call.getCompanyId(), call.getCustomerPhone());
        if (!open.isEmpty()) {
            CcTask t = open.get(0);
            call.setCustomerName(t.getCustomerName());
            call.setParcelId(t.getParcelId());
        }
        CcTicket ticket = mongo.findOne(new Query(Criteria.where("companyId").is(call.getCompanyId())
                .and("phone").in(CcRules.phoneVariants(call.getCustomerPhone())).and("status").in(CcRules.ACTIVE_TICKET))
                .with(Sort.by(Sort.Direction.DESC, "openedAt")), CcTicket.class);
        if (ticket != null) {
            call.setTicketId(ticket.getId());
            call.setTicketRef(ticket.getRef());
            if (call.getCustomerName() == null) call.setCustomerName(ticket.getCustomerName());
        }
    }

    private String queueOrBusy(TelephonyProvider p, CcCall call, CcSettings s, boolean mayOfferVoicemail) {
        if (mayOfferVoicemail && routing.availableAgents(call.getCompanyId(), call.getOfficeId(), s) == 0) {
            return p.answerInbound(call, new InboundStep(InboundStep.Kind.BUSY_CHOICE,
                    "All our agents are busy. To leave a message and get a call back, press 1. Or stay on the line.",
                    digitsUrl(p, call, "busy"), null, null, 6));
        }
        long now = System.currentTimeMillis();
        CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(call.getId()).and("status").is(CallStatus.RINGING)),
                new Update().set("status", CallStatus.QUEUED).set("queuedAt", now).set("updatedAt", now),
                FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (after == null) after = mongo.findById(call.getId(), CcCall.class);
        if (after == null || after.getStatus() != CallStatus.QUEUED && after.getStatus() != CallStatus.OFFERED) return p.ok();
        publish(after);
        String id = after.getId();
        // Offer once the provider has put the caller in the queue.
        CompletableFuture.runAsync(() -> routing.offerNext(id), CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS));
        String say = s.isRecordingEnabled() && !CcRules.blank(s.getRecordingNotice()) ? s.getRecordingNotice() + " Please hold." : "Please hold, an agent will be with you shortly.";
        return p.answerInbound(after, new InboundStep(InboundStep.Kind.QUEUE, say, null, null, telephony.holdMusic(), 0));
    }

    private HookResult digits(TelephonyProvider p, String callId, String step, String digits) {
        CcCall call = callId == null ? null : mongo.findById(callId, CcCall.class);
        if (call == null || CcRules.FINAL_STATUSES.contains(call.getStatus())) return xml(p, p.ok());
        CcSettings s = core.settings(call.getCompanyId());
        if ("menu".equals(step)) {
            String reason = "1".equals(digits) ? "Parcel delivery" : "2".equals(digits) ? "Complaint" : null;
            if (reason != null) call = update(call.getId(), new Update().set("reason", reason));
            return xml(p, queueOrBusy(p, call, s, true));
        }
        if ("busy".equals(step) && "1".equals(digits)) {
            long now = System.currentTimeMillis();
            CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(call.getId()).and("status").is(CallStatus.RINGING)),
                    new Update().set("status", CallStatus.MISSED).set("endReason", "Left a voicemail").set("updatedAt", now),
                    FindAndModifyOptions.options().returnNew(true), CcCall.class);
            if (after == null) return xml(p, p.ok());
            callback(after, "Asked for a call back at " + CcRules.hhmm(now), now, true);
            publish(after);
            return xml(p, p.answerInbound(after, new InboundStep(InboundStep.Kind.VOICEMAIL,
                    "Leave your name, number and message after the beep. Press the hash key when you're done.",
                    null, recordUrl(p, after, "voicemail"), null, 0)));
        }
        return xml(p, queueOrBusy(p, call, s, false));
    }

    // ---------------- The call ended ----------------

    void ended(CcCall call, ProviderEvent ev) {
        long now = System.currentTimeMillis();
        boolean customerLeg = Objects.equals(call.getProviderCallId(), ev.providerCallId()) || call.getProviderCallId() == null;
        if (call.getDirection() == Direction.INBOUND && !customerLeg) {
            // The agent's leg ended. Unanswered ring on their phone: the offer timed out.
            if (call.getStatus() == CallStatus.OFFERED && call.getOfferedTo() != null) {
                routing.endOffer(call.getId(), call.getOfferedTo(), OfferResult.TIMED_OUT, true);
            }
            return;
        }
        Update u = new Update().set("updatedAt", now);
        if (ev.cost() != null) u.set("cost", ev.cost());
        if (ev.currency() != null) u.set("currency", ev.currency());
        if (CcRules.FINAL_STATUSES.contains(call.getStatus())) {
            // Already ended (after hours, voicemail): keep the money and the length.
            if (call.getEndedAt() == null) u.set("endedAt", now);
            publish(update(call.getId(), u));
            storeRecording(call, ev.recordingUrl());
            return;
        }
        CallStatus to = finalStatus(call, ev);
        if (!CcRules.canMove(call.getDirection(), call.getStatus(), to)) return;
        Long answeredAt = call.getAnsweredAt();
        if (to == CallStatus.COMPLETED && answeredAt == null) {
            answeredAt = ev.durationSeconds() != null ? now - ev.durationSeconds() * 1000L : now;
            u.set("answeredAt", answeredAt);
        }
        u.set("status", to).set("endedAt", now).set("endReason", ev.endReason()).set("onHold", false).unset("holdStartedAt")
                .unset("offeredTo").unset("offerExpiresAt");
        if (answeredAt != null) u.set("talkSeconds", ev.durationSeconds() != null ? ev.durationSeconds() : CcRules.secondsBetween(answeredAt, now));
        if (call.getDirection() == Direction.INBOUND && call.getWaitSeconds() == null) {
            u.set("waitSeconds", CcRules.secondsBetween(call.getQueuedAt() != null ? call.getQueuedAt() : call.getCreatedAt(), answeredAt != null ? answeredAt : now));
        }
        if (call.getHangupBy() == null) u.set("hangupBy", HangupBy.CUSTOMER);
        if (call.isOnHold() && call.getHoldStartedAt() != null) u.inc("holdSeconds", (int) ((now - call.getHoldStartedAt()) / 1000));
        CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(call.getId()).and("status").is(call.getStatus())), u,
                FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (after == null) return;
        if (call.getOfferedTo() != null) {
            int idx = CcRouting.lastOfferIndex(call, call.getOfferedTo());
            if (idx >= 0) update(after.getId(), new Update().set("offers." + idx + ".result", OfferResult.CANCELLED));
            mongo.updateFirst(new Query(Criteria.where("_id").is(call.getOfferedTo()).and("offeredCallId").is(call.getId())),
                    new Update().unset("offeredCallId"), CcAgent.class);
            core.events().offerEnded(call.getOfferedTo(), after);
        }
        if (after.getAgentId() != null) {
            CcAgent a = mongo.findById(after.getAgentId(), CcAgent.class);
            if (a != null && after.getId().equals(a.getCurrentCallId())) core.setStatus(a.getAgentId(), AgentStatus.WRAP_UP, null, CcCore.SYSTEM_NAME, null);
        }
        if (to == CallStatus.MISSED) callback(after, "Missed call at " + CcRules.hhmm(after.getCreatedAt()), now, true);
        storeRecording(after, ev.recordingUrl());
        publish(after);
    }

    static CallStatus finalStatus(CcCall call, ProviderEvent ev) {
        if (call.getDirection() == Direction.INBOUND) {
            return call.getAnsweredAt() != null || call.getStatus() == CallStatus.IN_PROGRESS ? CallStatus.COMPLETED : CallStatus.MISSED;
        }
        if (call.getAnsweredAt() != null) return CallStatus.COMPLETED;
        return switch (ev.outcome()) {
            case COMPLETED -> CallStatus.COMPLETED;
            case BUSY -> CallStatus.BUSY;
            case FAILED -> CallStatus.FAILED;
            case CANCELLED -> CallStatus.CANCELLED;
            default -> ev.answered() ? CallStatus.COMPLETED : CallStatus.NO_ANSWER;
        };
    }

    /**
     * One CALLBACK task per number per day for missed, after-hours and voicemail calls, and the "we missed your
     * call" SMS once that day.
     */
    void callback(CcCall call, String reason, long dueAt, boolean sms) {
        if (call == null || CcRules.blank(call.getCustomerPhone())) return;
        String phone = CcRules.normPhone(call.getCustomerPhone());
        String key = "CALLBACK:missed:" + (phone == null ? call.getCustomerPhone() : phone) + ":" + CcRules.ymd(call.getCreatedAt());
        boolean existed = mongo.exists(new Query(Criteria.where("companyId").is(call.getCompanyId()).and("sourceKey").is(key)), CcTask.class);
        CcTask t = tasks.add(CcTask.builder().companyId(call.getCompanyId()).kind(TaskKind.CALLBACK).phone(phone != null ? phone : call.getCustomerPhone())
                .customerName(call.getCustomerName()).parcelId(call.getParcelId()).ticketId(call.getTicketId()).officeId(call.getOfficeId())
                .officeName(call.getOfficeName()).reason(reason).dueAt(dueAt).callId(call.getId()).hasVoicemail(call.isHasVoicemail())
                .sourceKey(key).build());
        if (existed && t.getStatus() == TaskStatus.OPEN) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(t.getId())), new Update().set("callId", call.getId()).set("reason", reason), CcTask.class);
        }
        update(call.getId(), new Update().set("callbackTaskId", t.getId()));
        if (!existed && sms && phone != null) {
            Map<String, String> v = core.values(null, call.getOfficeId(), call.getCustomerName());
            v.put("date", dueAt <= System.currentTimeMillis() + CcRules.HOUR ? "a short while" : CcRules.hhmm(dueAt));
            core.sendSystem(call.getCompanyId(), "tpl-missed-inbound", phone, v, call.getParcelId(), call.getTicketId(), t.getId(),
                    call.getOfficeId(), call.getCustomerName());
        }
    }

    /** The customer got through: callbacks for their earlier missed calls are done. */
    private void closeMissedCallbacks(CcCall call) {
        String phone = CcRules.normPhone(call.getCustomerPhone());
        if (phone == null) return;
        tasks.close(Criteria.where("companyId").is(call.getCompanyId()).and("kind").is(TaskKind.CALLBACK).and("phone").is(phone)
                .and("sourceKey").regex("^CALLBACK:missed:"), "Customer called back");
    }

    // ---------------- Recordings ----------------

    private HookResult recording(String callId, String type, String url, TelephonyProvider p) {
        CcCall call = callId == null ? null : mongo.findById(callId, CcCall.class);
        if (call == null || url == null) return xml(p, p.ok());
        if ("voicemail".equals(type)) storeVoicemail(call, url, p);
        else storeRecording(call, url);
        return xml(p, p.ok());
    }

    private void storeVoicemail(CcCall call, String url, TelephonyProvider p) {
        CompletableFuture.runAsync(() -> {
            try (InputStream in = p.downloadRecording(url)) {
                String key = store.key(call.getCompanyId(), call.getId(), "voicemail");
                store.put(key, in);
                CcCall after = update(call.getId(), new Update().set("voicemailKey", key).set("hasVoicemail", true));
                if (after != null && after.getCallbackTaskId() != null) {
                    mongo.updateFirst(new Query(Criteria.where("_id").is(after.getCallbackTaskId())), new Update().set("hasVoicemail", true), CcTask.class);
                }
                publish(after);
            } catch (Exception e) {
                log.warn("Couldn't keep voicemail for call {}: {}", call.getId(), e.getMessage());
            }
        });
    }

    private void storeRecording(CcCall call, String url) {
        if (url == null || call.getRecordingKey() != null) return;
        CcSettings s = core.settings(call.getCompanyId());
        if (!s.isRecordingEnabled() || Boolean.FALSE.equals(call.getRecordingConsent())) return;
        TelephonyProvider p = telephony.byName(call.getProvider());
        if (p == null) return;
        CompletableFuture.runAsync(() -> {
            try (InputStream in = p.downloadRecording(url)) {
                CcCall now = mongo.findById(call.getId(), CcCall.class);
                if (now == null || Boolean.FALSE.equals(now.getRecordingConsent())) return;
                String key = store.key(call.getCompanyId(), call.getId(), "calls");
                store.put(key, in);
                publish(update(call.getId(), new Update().set("recordingKey", key).set("recordingAvailable", true)));
                p.deleteRecording(url);
            } catch (Exception e) {
                log.warn("Couldn't keep recording for call {}: {}", call.getId(), e.getMessage());
            }
        });
    }

    // ---------------- Helpers ----------------

    private String digitsUrl(TelephonyProvider p, CcCall call, String step) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("callId", call.getId());
        q.put("step", step);
        return telephony.hookUrl(p, "digits", q);
    }

    private String recordUrl(TelephonyProvider p, CcCall call, String type) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("callId", call.getId());
        q.put("type", type);
        return telephony.hookUrl(p, "recording", q);
    }

    private CcCall update(String id, Update u) {
        return mongo.findAndModify(new Query(Criteria.where("_id").is(id)), u, FindAndModifyOptions.options().returnNew(true), CcCall.class);
    }

    private void publish(CcCall c) {
        if (c != null) core.events().callUpdated(c.getCompanyId(), c.getOfficeId(), c.getAgentId(), c);
    }

    private static HookResult xml(TelephonyProvider p, String body) {
        return new HookResult(body, p.contentType());
    }

    private static String nz(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }
}
