package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.CallStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;
import shortly.mandmcorp.dev.shortly.service.cc.CcRules;

/** Call figures for the board and reports (telephony spec 6.6, CallStats). */
@Service
public class CcCallStatsService {

    private final MongoTemplate mongo;

    public CcCallStatsService(CcCore core) {
        this.mongo = core.mongo();
    }

    public Map<String, Object> stats(String companyId, String officeId, long from, long to, boolean breakdown) {
        Criteria c = Criteria.where("companyId").is(companyId).and("createdAt").gte(from).lt(to);
        if (officeId != null) c = c.and("officeId").is(officeId);
        List<CcCall> calls = mongo.find(new Query(c), CcCall.class);
        Criteria w = Criteria.where("companyId").is(companyId).and("status").in(CallStatus.QUEUED, CallStatus.OFFERED);
        if (officeId != null) w = w.and("officeId").is(officeId);
        List<CcCall> waiting = mongo.find(new Query(w), CcCall.class);
        Map<String, Object> out = figures(calls);
        long now = System.currentTimeMillis();
        out.put("waiting", waiting.size());
        out.put("longestWaitSeconds", waiting.stream().map(x -> x.getQueuedAt() == null ? x.getCreatedAt() : x.getQueuedAt())
                .filter(Objects::nonNull).mapToLong(t -> (now - t) / 1000).max().orElse(0));
        if (breakdown) {
            out.put("byStation", group(calls, CcCall::getOfficeId, "officeId", CcCall::getOfficeName, "officeName"));
            out.put("byAgent", group(calls.stream().filter(x -> x.getAgentId() != null).toList(), CcCall::getAgentId, "agentId", CcCall::getAgentName, "name"));
        }
        return out;
    }

    private List<Map<String, Object>> group(List<CcCall> calls, Function<CcCall, String> key, String keyName,
                                            Function<CcCall, String> label, String labelName) {
        List<Map<String, Object>> out = new ArrayList<>();
        calls.stream().filter(x -> key.apply(x) != null).collect(Collectors.groupingBy(key, LinkedHashMap::new, Collectors.toList()))
                .forEach((k, list) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put(keyName, k);
                    m.put(labelName, list.stream().map(label).filter(Objects::nonNull).findFirst().orElse(null));
                    m.putAll(figures(list));
                    out.add(m);
                });
        return out;
    }

    static Map<String, Object> figures(List<CcCall> calls) {
        List<CcCall> in = calls.stream().filter(x -> x.getDirection() == Direction.INBOUND).toList();
        List<CcCall> out = calls.stream().filter(x -> x.getDirection() == Direction.OUTBOUND).toList();
        long answered = in.stream().filter(x -> x.getAnsweredAt() != null).count();
        long within20 = in.stream().filter(x -> x.getAnsweredAt() != null
                && x.getAnsweredAt() - (x.getQueuedAt() == null ? x.getCreatedAt() : x.getQueuedAt()) <= 20_000).count();
        long missed = in.stream().filter(x -> x.getStatus() == CallStatus.MISSED).count();
        long afterHours = in.stream().filter(x -> x.getStatus() == CallStatus.AFTER_HOURS).count();
        long queuedTotal = in.stream().filter(x -> x.getStatus() != CallStatus.AFTER_HOURS).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("incoming", in.size());
        m.put("answered", answered);
        m.put("missed", missed);
        m.put("afterHours", afterHours);
        m.put("answeredWithin20sPct", queuedTotal == 0 ? null : CcRules.round1(100.0 * within20 / queuedTotal));
        m.put("abandonedPct", in.isEmpty() ? null : CcRules.round1(100.0 * missed / in.size()));
        m.put("averageWaitSeconds", avg(in.stream().map(CcCall::getWaitSeconds).toList()));
        m.put("averageTalkSeconds", avg(calls.stream().filter(x -> x.getAnsweredAt() != null).map(CcCall::getTalkSeconds).toList()));
        m.put("averageWrapUpSeconds", avg(calls.stream().map(CcCall::getWrapUpSeconds).toList()));
        m.put("outgoing", out.size());
        m.put("outgoingAnswered", out.stream().filter(x -> x.getAnsweredAt() != null).count());
        m.put("costTotal", CcRules.round1(calls.stream().map(CcCall::getCost).filter(Objects::nonNull).mapToDouble(Double::doubleValue).sum() * 10) / 10.0);
        m.put("currency", calls.stream().map(CcCall::getCurrency).filter(Objects::nonNull).findFirst().orElse("GHS"));
        return m;
    }

    private static Long avg(List<Integer> v) {
        List<Integer> x = v.stream().filter(Objects::nonNull).toList();
        return x.isEmpty() ? null : Math.round(x.stream().mapToInt(Integer::intValue).average().orElse(0));
    }

    /** Money spent on calls today, for the daily cap. */
    public double spentToday(String companyId) {
        long start = CcRules.startOfDay(System.currentTimeMillis());
        return mongo.find(new Query(Criteria.where("companyId").is(companyId).and("createdAt").gte(start).and("cost").ne(null)), CcCall.class)
                .stream().mapToDouble(CcCall::getCost).sum();
    }
}
