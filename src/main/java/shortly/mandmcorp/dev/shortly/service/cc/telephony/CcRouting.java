package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentMode;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.OfferResult;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;

/**
 * Incoming-call routing (telephony spec 5): one offer at a time, the ticket owner first, then the agent who has
 * been free longest at the station (any station when inboundAnyStation). Two missed offers in a row put the
 * agent on a break. Offers are claimed with conditional updates on both the call and the agent.
 */
@Service
@Slf4j
public class CcRouting {

    public static final int MISSED_OFFERS_FOR_BREAK = 2;

    private final CcCore core;
    private final MongoTemplate mongo;
    private final CcTelephony telephony;

    public CcRouting(CcCore core, CcTelephony telephony) {
        this.core = core;
        this.mongo = core.mongo();
        this.telephony = telephony;
    }

    @PostConstruct
    void listen() {
        core.onAgentAvailable(this::agentFree);
    }

    /** Offers the call to the next agent; false when nobody can take it now (it stays QUEUED). */
    public boolean offerNext(String callId) {
        for (int tries = 0; tries < 5; tries++) {
            CcCall call = mongo.findById(callId, CcCall.class);
            if (call == null || call.getStatus() != CallStatus.QUEUED) return false;
            CcSettings s = core.settings(call.getCompanyId());
            CcAgent agent = pick(call, s, null);
            if (agent == null) return false;
            if (offer(call, agent, s)) return true;
        }
        return false;
    }

    /** Agents able to take an incoming call for this station now. */
    public long availableAgents(String companyId, String officeId, CcSettings s) {
        return mongo.count(new Query(freeAgents(companyId, s.isInboundAnyStation() ? null : officeId)), CcAgent.class);
    }

    private Criteria freeAgents(String companyId, String officeId) {
        Criteria c = Criteria.where("companyId").is(companyId).and("status").is(AgentStatus.AVAILABLE)
                .and("offeredCallId").is(null).and("currentCallId").is(null);
        if (officeId != null) c = c.and("officeId").is(officeId);
        return c;
    }

    CcAgent pick(CcCall call, CcSettings s, String onlyAgentId) {
        Set<String> tried = call.getOffers().stream().filter(o -> o.getResult() == OfferResult.DECLINED || o.getResult() == OfferResult.TIMED_OUT)
                .map(CcCall.Offer::getAgentId).collect(Collectors.toSet());
        if (onlyAgentId != null) {
            if (tried.contains(onlyAgentId)) return null;
            return mongo.findOne(new Query(freeAgents(call.getCompanyId(), null).and("_id").is(onlyAgentId)), CcAgent.class);
        }
        if (call.getTicketId() != null) {
            CcTicket t = mongo.findById(call.getTicketId(), CcTicket.class);
            if (t != null && t.getAssignedToId() != null && !tried.contains(t.getAssignedToId())) {
                CcAgent owner = mongo.findOne(new Query(freeAgents(call.getCompanyId(), null).and("_id").is(t.getAssignedToId())), CcAgent.class);
                if (owner != null) return owner;
            }
        }
        List<CcAgent> free = mongo.find(new Query(freeAgents(call.getCompanyId(), s.isInboundAnyStation() ? null : call.getOfficeId()))
                .with(Sort.by("since")), CcAgent.class);
        return free.stream().filter(a -> !tried.contains(a.getAgentId()))
                .filter(a -> a.getDevice() == null || a.getDevice().getMode() != AgentMode.PHONE || a.getDevice().getPhone() != null)
                .min(Comparator.comparingLong(CcAgent::getSince)).orElse(null);
    }

    private boolean offer(CcCall call, CcAgent agent, CcSettings s) {
        long now = System.currentTimeMillis();
        CcAgent held = mongo.findAndModify(new Query(freeAgents(call.getCompanyId(), null).and("_id").is(agent.getAgentId())),
                new Update().set("offeredCallId", call.getId()), FindAndModifyOptions.options().returnNew(true), CcAgent.class);
        if (held == null) return false;
        long expires = now + Math.max(5, s.getOfferSeconds()) * 1000L;
        AgentMode mode = held.getDevice() == null || held.getDevice().getMode() == null ? AgentMode.BROWSER : held.getDevice().getMode();
        CcCall offered = mongo.findAndModify(new Query(Criteria.where("_id").is(call.getId()).and("status").is(CallStatus.QUEUED)),
                new Update().set("status", CallStatus.OFFERED).set("offeredTo", held.getAgentId()).set("offerExpiresAt", expires)
                        .set("agentMode", mode).set("updatedAt", now)
                        .push("offers", CcCall.Offer.builder().agentId(held.getAgentId()).at(now).build()),
                FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (offered == null) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(held.getAgentId()).and("offeredCallId").is(call.getId())),
                    new Update().unset("offeredCallId"), CcAgent.class);
            return false;
        }
        if (mode == AgentMode.PHONE) {
            TelephonyProvider p = telephony.provider(s);
            try {
                String leg = p.ringAgentPhone(offered, offered.getToNumber(), held.getDevice().getPhone());
                if (leg != null) mongo.updateFirst(new Query(Criteria.where("_id").is(offered.getId())), new Update().addToSet("providerLegIds", leg), CcCall.class);
            } catch (ProviderDown e) {
                log.warn("Couldn't ring agent {}'s phone for call {}: {}", held.getAgentId(), offered.getId(), e.getMessage());
                endOffer(offered.getId(), held.getAgentId(), OfferResult.CANCELLED, false);
                return false;
            }
        }
        core.events().callIncoming(held.getAgentId(), offered);
        core.events().callUpdated(offered.getCompanyId(), offered.getOfficeId(), held.getAgentId(), offered);
        return true;
    }

    /**
     * Ends the agent's offer (declined, timed out, or the caller left) and, unless the call has ended, offers it
     * to the next agent. Safe to call twice: only the first call changes anything.
     */
    public CcCall endOffer(String callId, String agentId, OfferResult result, boolean offerAgain) {
        CcCall call = mongo.findById(callId, CcCall.class);
        if (call == null || !Objects.equals(call.getOfferedTo(), agentId)) return call;
        int idx = lastOfferIndex(call, agentId);
        Update u = new Update().unset("offeredTo").unset("offerExpiresAt").set("updatedAt", System.currentTimeMillis());
        if (idx >= 0) u.set("offers." + idx + ".result", result);
        if (call.getStatus() == CallStatus.OFFERED) u.set("status", CallStatus.QUEUED);
        CcCall after = mongo.findAndModify(new Query(Criteria.where("_id").is(callId).and("offeredTo").is(agentId)), u,
                FindAndModifyOptions.options().returnNew(true), CcCall.class);
        if (after == null) return call;
        Update a = new Update().unset("offeredCallId");
        if (result == OfferResult.TIMED_OUT) a.inc("missedOffersInRow", 1);
        CcAgent agent = mongo.findAndModify(new Query(Criteria.where("_id").is(agentId).and("offeredCallId").is(callId)), a,
                FindAndModifyOptions.options().returnNew(true), CcAgent.class);
        core.events().offerEnded(agentId, after);
        core.events().callUpdated(after.getCompanyId(), after.getOfficeId(), agentId, after);
        if (agent != null && result == OfferResult.TIMED_OUT && agent.getMissedOffersInRow() >= MISSED_OFFERS_FOR_BREAK
                && agent.getStatus() == AgentStatus.AVAILABLE) {
            core.setStatus(agentId, AgentStatus.BREAK, "Missed two calls", "ParcelFlow", null);
        }
        if (offerAgain && after.getStatus() == CallStatus.QUEUED) offerNext(callId);
        return after;
    }

    static int lastOfferIndex(CcCall call, String agentId) {
        for (int i = call.getOffers().size() - 1; i >= 0; i--) {
            if (Objects.equals(call.getOffers().get(i).getAgentId(), agentId)) return i;
        }
        return -1;
    }

    /** An agent became free: give them the longest-waiting call they may take. */
    public void agentFree(CcAgent agent) {
        if (agent == null || agent.getCurrentCallId() != null || agent.getOfferedCallId() != null) return;
        CcSettings s = core.settings(agent.getCompanyId());
        if (!s.isTelephonyEnabled()) return;
        Criteria c = Criteria.where("companyId").is(agent.getCompanyId()).and("status").is(CallStatus.QUEUED).and("direction").is(Direction.INBOUND);
        if (!s.isInboundAnyStation()) c = c.and("officeId").is(agent.getOfficeId());
        List<CcCall> waiting = mongo.find(new Query(c).with(Sort.by("queuedAt")).limit(20), CcCall.class);
        for (CcCall call : waiting) {
            CcAgent fresh = pick(call, s, agent.getAgentId());
            if (fresh != null && offer(call, fresh, s)) return;
        }
    }
}
