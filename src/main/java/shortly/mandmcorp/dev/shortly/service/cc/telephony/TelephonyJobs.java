package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.util.List;

import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.HangupBy;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.OfferResult;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.QaStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcQaReview;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;
import shortly.mandmcorp.dev.shortly.service.cc.CcRules;

/** Offer time-outs, long waits, stuck calls and recording clean-up (telephony spec 5, 7, 9). */
@Component
@Slf4j
public class TelephonyJobs {

    private final CcCore core;
    private final MongoTemplate mongo;
    private final CcRouting routing;
    private final CcHookService hooks;
    private final CcRecordingStore store;

    public TelephonyJobs(CcCore core, CcRouting routing, CcHookService hooks, CcRecordingStore store) {
        this.core = core;
        this.mongo = core.mongo();
        this.routing = routing;
        this.hooks = hooks;
        this.store = store;
    }

    /** Every few seconds: offers nobody answered move on; waiting calls go to agents who became free. */
    @Scheduled(fixedDelayString = "${shortly.cc.offer-check-ms:5000}", initialDelay = 30000)
    public void offers() {
        try {
            long now = System.currentTimeMillis();
            for (CcCall c : mongo.find(new Query(Criteria.where("status").is(CallStatus.OFFERED).and("offerExpiresAt").lt(now)), CcCall.class)) {
                routing.endOffer(c.getId(), c.getOfferedTo(), OfferResult.TIMED_OUT, true);
            }
            for (CcCall c : mongo.find(new Query(Criteria.where("status").is(CallStatus.QUEUED).and("direction").is(Direction.INBOUND)), CcCall.class)) {
                routing.offerNext(c.getId());
                waitedTooLong(c, now);
            }
        } catch (RuntimeException e) {
            log.warn("Call offer check failed: {}", e.getMessage());
        }
    }

    /**
     * Past maxWait the caller gets a CALLBACK task. Africa's Talking can't move a queued caller to voicemail, so
     * the caller stays in the queue; the call is MISSED only if they hang up before an agent answers.
     */
    private void waitedTooLong(CcCall c, long now) {
        if (c.getCallbackTaskId() != null || c.getQueuedAt() == null) return;
        CcSettings s = core.settings(c.getCompanyId());
        if (s.getMaxWaitSeconds() <= 0 || now - c.getQueuedAt() < s.getMaxWaitSeconds() * 1000L) return;
        hooks.callback(c, "Waited " + (now - c.getQueuedAt()) / 60000 + " min at " + CcRules.hhmm(c.getQueuedAt()), now, false);
    }

    /** Every minute: calls whose end notification never came. */
    @Scheduled(fixedDelayString = "${shortly.cc.stuck-check-ms:60000}", initialDelay = 60000)
    public void stuckCalls() {
        try {
            long now = System.currentTimeMillis();
            end(Criteria.where("status").in(CallStatus.INITIATED, CallStatus.RINGING).and("createdAt").lt(now - 2 * CcRules.MIN), now, false);
            end(Criteria.where("status").is(CallStatus.IN_PROGRESS).and("answeredAt").lt(now - 2 * CcRules.HOUR), now, true);
            end(Criteria.where("status").in(CallStatus.QUEUED, CallStatus.OFFERED).and("queuedAt").lt(now - 2 * CcRules.HOUR), now, false);
        } catch (RuntimeException e) {
            log.warn("Stuck call check failed: {}", e.getMessage());
        }
    }

    private void end(Criteria c, long now, boolean answered) {
        List<CcCall> stuck = mongo.find(new Query(c), CcCall.class);
        for (CcCall call : stuck) {
            // Waiting inbound calls stay RINGING while the caller is in the menu: give those the same 2 minutes.
            CallStatus to = answered ? CallStatus.COMPLETED
                    : call.getDirection() == Direction.INBOUND ? CallStatus.MISSED : CallStatus.FAILED;
            Update u = new Update().set("status", to).set("endedAt", now).set("endReason", "No end notice from the provider")
                    .set("hangupBy", HangupBy.SYSTEM).set("updatedAt", now).unset("offeredTo").unset("offerExpiresAt");
            if (answered) u.set("talkSeconds", CcRules.secondsBetween(call.getAnsweredAt(), now));
            CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(call.getId()).and("status").is(call.getStatus())), u,
                    FindAndModifyOptions.options().returnNew(true), CcCall.class);
            if (after == null) continue;
            log.info("Closed stuck call {} as {}", call.getId(), to);
            if (call.getOfferedTo() != null) {
                mongo.updateFirst(new Query(Criteria.where("_id").is(call.getOfferedTo()).and("offeredCallId").is(call.getId())),
                        new Update().unset("offeredCallId"), CcAgent.class);
            }
            if (after.getAgentId() != null) {
                CcAgent a = mongo.findById(after.getAgentId(), CcAgent.class);
                if (a != null && after.getId().equals(a.getCurrentCallId())) core.setStatus(a.getAgentId(), AgentStatus.WRAP_UP, null, CcCore.SYSTEM_NAME, null);
            }
            if (to == CallStatus.MISSED) hooks.callback(after, "Missed call at " + CcRules.hhmm(after.getCreatedAt()), now, true);
            core.events().callUpdated(after.getCompanyId(), after.getOfficeId(), after.getAgentId(), after);
        }
    }

    /** Nightly: recordings past the company's retention, unless an open ticket or a disputed review needs them. */
    @Scheduled(cron = "${shortly.cc.recording-cron:0 30 2 * * *}", zone = "Africa/Accra")
    public void recordingRetention() {
        long now = System.currentTimeMillis();
        List<CcCall> withAudio = mongo.find(new Query(new Criteria().orOperator(Criteria.where("recordingKey").ne(null),
                Criteria.where("voicemailKey").ne(null)).and("endedAt").ne(null)), CcCall.class);
        int removed = 0;
        for (CcCall c : withAudio) {
            try {
                CcSettings s = core.settings(c.getCompanyId());
                int days = s.getRecordingRetentionDays() <= 0 ? 90 : s.getRecordingRetentionDays();
                if (now - c.getEndedAt() < days * CcRules.DAY) continue;
                if (c.getTicketId() != null && mongo.exists(new Query(Criteria.where("_id").is(c.getTicketId())
                        .and("status").in(CcRules.ACTIVE_TICKET)), CcTicket.class)) continue;
                if (c.getInteractionId() != null && mongo.exists(new Query(Criteria.where("interactionId").is(c.getInteractionId())
                        .and("status").is(QaStatus.DISPUTED)), CcQaReview.class)) continue;
                store.delete(c.getRecordingKey());
                store.delete(c.getVoicemailKey());
                mongo.updateFirst(new Query(Criteria.where("_id").is(c.getId())), new Update().unset("recordingKey").unset("voicemailKey")
                        .set("recordingAvailable", false), CcCall.class);
                removed++;
            } catch (RuntimeException e) {
                log.warn("Recording clean-up failed for call {}: {}", c.getId(), e.getMessage());
            }
        }
        if (removed > 0) log.info("Removed {} old call recordings", removed);
    }
}
