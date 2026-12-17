package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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

import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.QaStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcInteraction;
import shortly.mandmcorp.dev.shortly.model.cc.CcQaReview;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;

/** Quality reviews (spec 4.6). */
@Service
public class CcQaService {

    private final CcCore core;
    private final MongoTemplate mongo;

    public CcQaService(CcCore core) {
        this.core = core;
        this.mongo = core.mongo();
    }

    public List<CcQaReview> list(String agentId, String status, String officeId) {
        User me = CcAccess.caller();
        Criteria c = Criteria.where("companyId").is(me.getCompanyId());
        if (CcAccess.isAgent(me)) c = c.and("agentId").is(me.getUserId());
        else {
            String station = CcAccess.stationFilter(me, officeId, true);
            if (station != null) c = c.and("officeId").is(station);
            if (!CcRules.blank(agentId)) c = c.and("agentId").is(agentId);
        }
        QaStatus st = CcRules.parseEnum(QaStatus.class, status);
        if (st != null) c = c.and("status").is(st);
        return mongo.find(new Query(c).with(Sort.by(Sort.Direction.DESC, "at")).limit(500), CcQaReview.class);
    }

    /** A fair sample for this week: per agent, one per distinct outcome first, then the rest; mismatches first. */
    public List<CcInteraction> sample(String officeId) {
        User me = CcAccess.supervisor();
        CcSettings s = core.settings(me.getCompanyId());
        String station = CcAccess.stationFilter(me, officeId, true);
        long now = System.currentTimeMillis();
        long weekAgo = now - 7 * CcRules.DAY;
        Criteria c = Criteria.where("companyId").is(me.getCompanyId()).and("channel").is(Channel.CALL).and("reached").is(true)
                .and("reviewed").ne(true).and("startedAt").gte(weekAgo).and("agentId").nin(CcCore.SYSTEM_ID, me.getUserId());
        if (station != null) c = c.and("officeId").is(station);
        List<CcInteraction> pool = mongo.find(new Query(c), CcInteraction.class);
        // Mismatched calls are reviewed whether reached or not.
        Criteria mc = Criteria.where("companyId").is(me.getCompanyId()).and("outcomeMismatch").is(true).and("reviewed").ne(true)
                .and("startedAt").gte(weekAgo).and("agentId").ne(me.getUserId());
        if (station != null) mc = mc.and("officeId").is(station);
        List<CcInteraction> mismatched = mongo.find(new Query(mc), CcInteraction.class);
        Map<String, List<CcInteraction>> byAgent = new LinkedHashMap<>();
        for (CcInteraction i : mismatched) byAgent.computeIfAbsent(i.getAgentId(), k -> new ArrayList<>()).add(i);
        for (CcInteraction i : pool) byAgent.computeIfAbsent(i.getAgentId(), k -> new ArrayList<>()).add(i);
        Map<String, Long> done = mongo.find(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("at").gte(weekAgo)), CcQaReview.class)
                .stream().collect(Collectors.groupingBy(CcQaReview::getAgentId, Collectors.counting()));
        List<CcInteraction> out = new ArrayList<>();
        for (Map.Entry<String, List<CcInteraction>> e : byAgent.entrySet()) {
            int need = (int) Math.max(0, s.getQaPerAgentWeekly() - done.getOrDefault(e.getKey(), 0L));
            if (need == 0) continue;
            List<CcInteraction> list = new ArrayList<>(e.getValue());
            List<CcInteraction> first = list.stream().filter(CcInteraction::isOutcomeMismatch).distinct().collect(Collectors.toCollection(ArrayList::new));
            List<CcInteraction> rest = list.stream().filter(i -> !i.isOutcomeMismatch()).collect(Collectors.toCollection(ArrayList::new));
            Collections.shuffle(rest);
            Set<String> outcomes = new LinkedHashSet<>();
            List<CcInteraction> picked = new ArrayList<>();
            for (CcInteraction i : first) if (picked.size() < need && picked.stream().noneMatch(p -> p.getId().equals(i.getId()))) picked.add(i);
            for (CcInteraction i : rest) if (picked.size() < need && outcomes.add(String.valueOf(i.getDisposition()))) picked.add(i);
            for (CcInteraction i : rest) if (picked.size() < need && !picked.contains(i)) picked.add(i);
            out.addAll(picked);
        }
        return out;
    }

    public record NewReview(String interactionId, List<CcQaReview.Score> scores, Boolean criticalFail, String comments) {}

    public CcQaReview create(NewReview in) {
        User me = CcAccess.supervisor();
        if (in == null || CcRules.blank(in.interactionId())) throw new FieldValidationException("interactionId", "Choose the call to review.");
        CcInteraction i = mongo.findById(in.interactionId(), CcInteraction.class);
        if (i == null) throw CcAccess.notFound("Call not found");
        CcAccess.requireCompany(me, i.getCompanyId(), "Call");
        if (Objects.equals(i.getAgentId(), me.getUserId())) throw CcAccess.forbidden("You can't review your own call.");
        if (CcAccess.isManager(me) && !Objects.equals(i.getOfficeId(), CcAccess.officeOf(me))) throw CcAccess.forbidden("That call belongs to another station.");
        boolean critical = Boolean.TRUE.equals(in.criticalFail());
        Map<String, String> p = CcRules.qaProblems(in.scores(), critical, in.comments());
        if (!p.isEmpty()) throw new FieldValidationException(p);
        CcInteraction claimed = mongo.findAndModify(new Query(Criteria.where("_id").is(i.getId()).and("reviewed").ne(true)),
                new Update().set("reviewed", true), FindAndModifyOptions.options().returnNew(true), CcInteraction.class);
        if (claimed == null) throw CcAccess.conflict("This call has already been reviewed.");
        int total = CcRules.qaTotal(in.scores(), critical);
        try {
            return mongo.insert(CcQaReview.builder().companyId(me.getCompanyId()).interactionId(i.getId()).agentId(i.getAgentId())
                    .agentName(i.getAgentName()).officeId(i.getOfficeId()).reviewerId(me.getUserId()).reviewerName(me.getName())
                    .at(System.currentTimeMillis()).scores(in.scores()).criticalFail(critical).total(total).passed(!critical && total >= CcRules.QA_PASS)
                    .comments(CcRules.blank(in.comments()) ? null : in.comments().trim()).status(QaStatus.SUBMITTED).build());
        } catch (RuntimeException e) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(i.getId())), new Update().set("reviewed", false), CcInteraction.class);
            throw e;
        }
    }

    public CcQaReview acknowledge(String id, String comment) {
        User me = CcAccess.caller();
        CcQaReview r = own(me, id);
        return move(r, QaStatus.SUBMITTED, new Update().set("status", QaStatus.ACKNOWLEDGED)
                .set("agentComment", CcRules.blank(comment) ? null : comment.trim()));
    }

    public CcQaReview dispute(String id, String note) {
        User me = CcAccess.caller();
        if (CcRules.blank(note)) throw new FieldValidationException("note", "Say what you disagree with.");
        CcQaReview r = own(me, id);
        return move(r, QaStatus.SUBMITTED, new Update().set("status", QaStatus.DISPUTED).set("disputeNote", note.trim()));
    }

    public record Decision(String outcome, String note, List<CcQaReview.Score> scores, Boolean criticalFail) {}

    public CcQaReview decide(String id, Decision in) {
        User me = CcAccess.supervisor();
        CcQaReview r = get(me, id);
        CcAccess.requireStation(me, r.getOfficeId());
        if (Objects.equals(r.getReviewerId(), me.getUserId())) throw CcAccess.forbidden("A different supervisor must decide the dispute.");
        if (Objects.equals(r.getAgentId(), me.getUserId())) throw CcAccess.forbidden("You can't decide a dispute about your own call.");
        QaStatus to = CcRules.parseEnum(QaStatus.class, in == null ? null : in.outcome());
        Map<String, String> p = new LinkedHashMap<>();
        if (to != QaStatus.UPHELD && to != QaStatus.REVISED) p.put("outcome", "Choose upheld or revised.");
        if (in == null || CcRules.blank(in.note())) p.put("note", "Explain the decision.");
        if (to == QaStatus.REVISED) p.putAll(CcRules.qaProblems(in.scores(), Boolean.TRUE.equals(in.criticalFail()), in.note()));
        if (!p.isEmpty()) throw new FieldValidationException(p);
        Update u = new Update().set("status", to).set("decisionNote", in.note().trim()).set("decidedByName", me.getName())
                .set("decidedAt", System.currentTimeMillis());
        if (to == QaStatus.REVISED) {
            boolean critical = Boolean.TRUE.equals(in.criticalFail());
            int total = CcRules.qaTotal(in.scores(), critical);
            u.set("scores", in.scores()).set("criticalFail", critical).set("total", total).set("passed", !critical && total >= CcRules.QA_PASS);
        }
        return move(r, QaStatus.DISPUTED, u);
    }

    /** QA averages per agent for a period, for the HR performance review. */
    public List<Map<String, Object>> averages(String from, String to, String officeId) {
        User me = CcAccess.supervisor();
        String station = CcAccess.stationFilter(me, officeId, true);
        long now = System.currentTimeMillis();
        long f = CcBoardService.bound(from, false, now - 30 * CcRules.DAY);
        long t = CcBoardService.bound(to, true, now + 1);
        Criteria c = Criteria.where("companyId").is(me.getCompanyId()).and("at").gte(f).lt(t);
        if (station != null) c = c.and("officeId").is(station);
        Map<String, List<CcQaReview>> by = mongo.find(new Query(c), CcQaReview.class).stream()
                .collect(Collectors.groupingBy(CcQaReview::getAgentId, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> out = new ArrayList<>();
        by.forEach((agent, list) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("agentId", agent);
            m.put("name", list.get(0).getAgentName());
            m.put("count", list.size());
            m.put("average", CcRules.round1(list.stream().mapToInt(CcQaReview::getTotal).average().orElse(0)));
            m.put("passRatePct", CcRules.round1(100.0 * list.stream().filter(CcQaReview::isPassed).count() / list.size()));
            m.put("criticalFails", list.stream().filter(CcQaReview::isCriticalFail).count());
            out.add(m);
        });
        return out;
    }

    private CcQaReview own(User me, String id) {
        CcQaReview r = get(me, id);
        if (!Objects.equals(r.getAgentId(), me.getUserId())) throw CcAccess.forbidden("Only the agent reviewed can do that.");
        return r;
    }

    private CcQaReview get(User me, String id) {
        CcQaReview r = mongo.findById(id, CcQaReview.class);
        if (r == null) throw CcAccess.notFound("Review not found");
        CcAccess.requireCompany(me, r.getCompanyId(), "Review");
        return r;
    }

    private CcQaReview move(CcQaReview r, QaStatus from, Update u) {
        CcQaReview out = mongo.findAndModify(new Query(Criteria.where("_id").is(r.getId()).and("status").is(from)), u,
                FindAndModifyOptions.options().returnNew(true), CcQaReview.class);
        if (out == null) throw CcAccess.conflict("This review is " + r.getStatus().name().toLowerCase() + ", so that can't be done now.");
        return out;
    }
}
