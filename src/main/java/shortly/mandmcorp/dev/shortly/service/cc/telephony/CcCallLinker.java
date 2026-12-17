package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.util.Objects;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.service.cc.CcAccess;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;
import shortly.mandmcorp.dev.shortly.service.cc.CcRules;

/** Links a saved outcome to its call (telephony spec 6.5). */
@Service
public class CcCallLinker {

    private final CcCore core;
    private final MongoTemplate mongo;

    public CcCallLinker(CcCore core) {
        this.core = core;
        this.mongo = core.mongo();
    }

    /** The call an outcome is about: this agent's, ended and without an outcome yet. Null when no callId. */
    public CcCall check(User me, String callId) {
        if (CcRules.blank(callId)) return null;
        CcCall c = mongo.findById(callId, CcCall.class);
        if (c == null) throw CcAccess.notFound("Call not found");
        CcAccess.requireCompany(me, c.getCompanyId(), "Call");
        if (!Objects.equals(c.getAgentId(), me.getUserId())) throw CcAccess.conflict("That call isn't yours.");
        if (!CcRules.FINAL_STATUSES.contains(c.getStatus())) throw CcAccess.conflict("End the call before saving the outcome.");
        if (c.getInteractionId() != null) throw CcAccess.conflict("This call already has an outcome.");
        return c;
    }

    /** Marks the call as having this outcome (one only), records the wrap-up time and lets the agent go. */
    public void attach(CcCall c, String interactionId) {
        if (c == null) return;
        long now = System.currentTimeMillis();
        Update u = new Update().set("interactionId", interactionId).set("updatedAt", now);
        if (c.getEndedAt() != null) u.set("wrapUpSeconds", CcRules.secondsBetween(c.getEndedAt(), now));
        var res = mongo.updateFirst(new Query(Criteria.where("_id").is(c.getId()).and("interactionId").is(null)), u, CcCall.class);
        if (res.getModifiedCount() == 0) throw CcAccess.conflict("This call already has an outcome.");
        mongo.updateFirst(new Query(Criteria.where("_id").is(c.getAgentId()).and("currentCallId").is(c.getId())),
                new Update().unset("currentCallId"), CcAgent.class);
    }

    /** The agent has an ended call whose outcome isn't saved yet (blocks AVAILABLE and new calls). */
    public boolean outcomeDue(String agentId) {
        CcAgent a = mongo.findById(agentId, CcAgent.class);
        if (a == null || a.getCurrentCallId() == null) return false;
        CcCall c = mongo.findById(a.getCurrentCallId(), CcCall.class);
        return c != null && c.getInteractionId() == null && CcRules.FINAL_STATUSES.contains(c.getStatus());
    }

    public static boolean isWrapUp(CcAgent a) {
        return a != null && a.getStatus() == AgentStatus.WRAP_UP;
    }
}
