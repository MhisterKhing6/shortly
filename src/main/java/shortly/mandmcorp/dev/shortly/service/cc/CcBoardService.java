package shortly.mandmcorp.dev.shortly.service.cc;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.SlaState;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcInteraction;
import shortly.mandmcorp.dev.shortly.model.cc.CcQaReview;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcCallLinker;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcCallStatsService;

/** Agents, the supervisor board and reports (spec 4.5, telephony spec 6.6). */
@Service
public class CcBoardService {

    private final CcCore core;
    private final CcCallLinker calls;
    private final CcCallStatsService callStats;
    private final MongoTemplate mongo;

    public CcBoardService(CcCore core, CcCallLinker calls, CcCallStatsService callStats) {
        this.core = core;
        this.calls = calls;
        this.callStats = callStats;
        this.mongo = core.mongo();
    }

    // ---------------- Agents ----------------

    public List<Map<String, Object>> agents(String officeId) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        String station = CcAccess.stationFilter(me, officeId, true);
        return rows(me.getCompanyId(), station, s);
    }

    List<Map<String, Object>> rows(String companyId, String station, CcSettings s) {
        List<User> people = core.users(companyId, UserRole.CALLCENTER, station);
        long today = CcRules.startOfDay(System.currentTimeMillis());
        List<CcInteraction> todays = mongo.find(new Query(Criteria.where("companyId").is(companyId).and("startedAt").gte(today)
                .and("agentId").in(people.stream().map(User::getUserId).toList())), CcInteraction.class);
        Map<String, List<CcInteraction>> byAgent = todays.stream().collect(Collectors.groupingBy(CcInteraction::getAgentId));
        List<Map<String, Object>> out = new ArrayList<>();
        for (User u : people) {
            CcAgent a = core.agent(u);
            out.add(row(a, byAgent.getOrDefault(u.getUserId(), List.of()), s));
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("name"))));
        return out;
    }

    private Map<String, Object> row(CcAgent a, List<CcInteraction> todays, CcSettings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentId", a.getAgentId());
        m.put("name", a.getName());
        m.put("officeId", a.getOfficeId());
        m.put("officeName", core.officeName(a.getOfficeId()));
        m.put("status", a.getStatus());
        m.put("since", a.getSince());
        m.put("currentTaskId", a.getCurrentTaskId());
        m.put("statusNote", a.getStatusNote());
        m.put("device", a.getDevice());
        List<CcInteraction> callsToday = todays.stream().filter(i -> i.getChannel() == Channel.CALL).toList();
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("calls", callsToday.size());
        t.put("reached", callsToday.stream().filter(CcInteraction::isReached).count());
        t.put("handled", todays.stream().map(i -> i.getTaskId() == null ? i.getId() : i.getTaskId()).distinct().count());
        t.put("avgHandleSec", callsToday.isEmpty() ? null : Math.round(callsToday.stream()
                .mapToLong(i -> i.getStartedAt() == null || i.getEndedAt() == null ? 0 : (i.getEndedAt() - i.getStartedAt()) / 1000).average().orElse(0)));
        m.put("today", t);
        String customer = null;
        if (a.getCurrentCallId() != null) {
            CcCall c = mongo.findById(a.getCurrentCallId(), CcCall.class);
            if (c != null) customer = c.getCustomerName() != null ? c.getCustomerName() : CcRules.maskPhone(c.getCustomerPhone());
        }
        if (customer == null && a.getCurrentTaskId() != null) {
            CcTask task = mongo.findById(a.getCurrentTaskId(), CcTask.class);
            if (task != null) customer = task.getCustomerName();
        }
        m.put("currentCustomer", customer);
        m.put("longWrapUp", a.getStatus() == AgentStatus.WRAP_UP && System.currentTimeMillis() - a.getSince() > s.getWrapUpSeconds() * 1000L);
        return m;
    }

    public Map<String, Object> me() {
        User me = CcAccess.caller();
        CcAgent a = core.agent(me);
        CcSettings s = core.settings(me.getCompanyId());
        long today = CcRules.startOfDay(System.currentTimeMillis());
        List<CcInteraction> todays = mongo.find(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("agentId").is(me.getUserId())
                .and("startedAt").gte(today)), CcInteraction.class);
        Map<String, Object> m = row(a, todays, s);
        m.put("missedOffersInRow", a.getMissedOffersInRow());
        m.put("currentCall", currentCall(a));
        m.put("telephonyEnabled", s.isTelephonyEnabled());
        return m;
    }

    /** The call the agent is on; else the ended call whose outcome is due; else a call ringing for them. */
    public CcCall currentCall(CcAgent a) {
        if (a.getCurrentCallId() != null) {
            CcCall c = mongo.findById(a.getCurrentCallId(), CcCall.class);
            if (c != null && (CcRules.LIVE_STATUSES.contains(c.getStatus()) || c.getInteractionId() == null)) return c;
        }
        return mongo.findOne(new Query(Criteria.where("offeredTo").is(a.getAgentId()).and("status").is("OFFERED")), CcCall.class);
    }

    public Map<String, Object> setStatus(String status) {
        User me = CcAccess.caller();
        AgentStatus to = CcRules.parseEnum(AgentStatus.class, status);
        if (to == null || to == AgentStatus.ON_CALL)
            throw new FieldValidationException("status", "Choose available, wrap-up, break or offline. On a call is set by taking a task.");
        CcAgent a = core.agent(me);
        if (to == AgentStatus.AVAILABLE && calls.outcomeDue(a.getAgentId())) throw CcAccess.conflict("Save the outcome of your last call first.");
        if (to != AgentStatus.AVAILABLE && a.getCurrentCallId() != null) {
            CcCall c = mongo.findById(a.getCurrentCallId(), CcCall.class);
            if (c != null && CcRules.LIVE_STATUSES.contains(c.getStatus()) && to != AgentStatus.WRAP_UP)
                throw CcAccess.conflict("You're on a call. End it first.");
        }
        Update extra = new Update();
        if (to == AgentStatus.AVAILABLE) extra.set("missedOffersInRow", 0);
        core.setStatus(a.getAgentId(), to, null, me.getName(), extra);
        return me();
    }

    // ---------------- Board ----------------

    public Map<String, Object> board(String officeId) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        String station = CcAccess.stationFilter(me, officeId, s.isAgentsAllStations());
        long now = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("at", now);

        Criteria tc = Criteria.where("companyId").is(me.getCompanyId()).and("status").is(TaskStatus.OPEN);
        if (station != null) tc = tc.and("officeId").is(station);
        List<CcTask> open = mongo.find(new Query(tc), CcTask.class);
        List<Map<String, Object>> queue = new ArrayList<>();
        for (TaskKind k : TaskKind.values()) {
            List<CcTask> ofKind = open.stream().filter(t -> t.getKind() == k).toList();
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("kind", k);
            q.put("open", ofKind.size());
            q.put("workable", ofKind.stream().filter(t -> CcRules.isWorkable(t, null, now, s)).count());
            q.put("overdue", ofKind.stream().filter(t -> t.getDueAt() != null && t.getDueAt() < now).count());
            q.put("oldestAt", ofKind.stream().map(CcTask::getCreatedAt).filter(Objects::nonNull).min(Long::compare).orElse(null));
            queue.add(q);
        }
        out.put("queue", queue);

        Criteria kc = Criteria.where("companyId").is(me.getCompanyId()).and("status").in(CcRules.ACTIVE_TICKET);
        if (station != null) kc = kc.and("officeId").is(station);
        List<CcTicket> active = mongo.find(new Query(kc), CcTicket.class);
        Map<String, Object> tk = new LinkedHashMap<>();
        tk.put("open", active.size());
        tk.put("atRisk", active.stream().filter(t -> CcRules.slaState(t, now) == SlaState.AT_RISK).count());
        tk.put("breached", active.stream().filter(t -> CcRules.slaState(t, now) == SlaState.BREACHED).count());
        tk.put("unassigned", active.stream().filter(t -> t.getAssignedToId() == null).count());
        tk.put("responseOverdue", active.stream().filter(t -> CcRules.responseOverdue(t, now)).count());
        tk.put("byCategory", active.stream().collect(Collectors.groupingBy(t -> t.getCategory().name(), LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream().map(e -> Map.of("category", e.getKey(), "count", e.getValue())).toList());
        out.put("tickets", tk);

        List<Map<String, Object>> agents = rows(me.getCompanyId(), station, s);
        out.put("agents", agents);

        long dayStart = CcRules.startOfDay(now);
        Criteria ic = Criteria.where("companyId").is(me.getCompanyId()).and("startedAt").gte(dayStart);
        if (station != null) ic = ic.and("officeId").is(station);
        List<CcInteraction> today = mongo.find(new Query(ic), CcInteraction.class);
        Criteria rc = Criteria.where("companyId").is(me.getCompanyId()).and("resolvedAt").gte(dayStart);
        if (station != null) rc = rc.and("officeId").is(station);
        out.put("today", CcRules.kpisOf(contacts(today), mongo.find(new Query(rc), CcTicket.class), qaTotals(me.getCompanyId(), station, dayStart, now + 1)));
        List<Map<String, Object>> hourly = new ArrayList<>();
        for (int h = 8; h <= 19; h++) {
            final int hour = h;
            List<CcInteraction> inHour = today.stream().filter(i -> i.getChannel() == Channel.CALL
                    && Instant.ofEpochMilli(i.getStartedAt()).atZone(CcRules.ZONE).getHour() == hour).toList();
            hourly.add(Map.of("hour", h, "calls", inHour.size(), "reached", inHour.stream().filter(CcInteraction::isReached).count()));
        }
        out.put("hourly", hourly);
        out.put("calls", callStats.stats(me.getCompanyId(), station, dayStart, now + 1, false));
        out.put("alerts", alerts(open, active, agents, now));
        return out;
    }

    private static List<String> alerts(List<CcTask> open, List<CcTicket> tickets, List<Map<String, Object>> agents, long now) {
        List<String> a = new ArrayList<>();
        long urgent = tickets.stream().filter(t -> t.getPriority() == TicketPriority.URGENT && CcRules.responseOverdue(t, now)).count();
        if (urgent > 0) a.add(urgent + " urgent complaint" + (urgent == 1 ? " is" : "s are") + " past the first-response time.");
        long failed = open.stream().filter(t -> t.getKind() == TaskKind.FAILED_DELIVERY && t.getCreatedAt() != null
                && now - t.getCreatedAt() > 30 * CcRules.MIN && t.getAttempts() == 0).count();
        if (failed > 0) a.add(failed + " failed deliver" + (failed == 1 ? "y has" : "ies have") + " waited over 30 minutes.");
        long late = open.stream().filter(t -> t.getKind() == TaskKind.CALLBACK && t.getDueAt() != null && now - t.getDueAt() > 15 * CcRules.MIN).count();
        if (late > 0) a.add(late + " callback" + (late == 1 ? " is" : "s are") + " more than 15 minutes late.");
        if (!agents.isEmpty() && agents.stream().noneMatch(r -> r.get("status") == AgentStatus.AVAILABLE || r.get("status") == AgentStatus.ON_CALL))
            a.add("No agents are available.");
        for (Map<String, Object> r : agents) {
            if (r.get("status") == AgentStatus.BREAK && now - (long) r.get("since") > 30 * CcRules.MIN)
                a.add(r.get("name") + " has been on break for " + CcRules.duration((now - (long) r.get("since")) / CcRules.MIN) + ".");
            if (Boolean.TRUE.equals(r.get("longWrapUp")))
                a.add(r.get("name") + " has been in wrap-up for " + CcRules.duration((now - (long) r.get("since")) / CcRules.MIN) + ".");
        }
        return a;
    }

    // ---------------- Reports ----------------

    public Map<String, Object> reports(String from, String to, String officeId, String agentId) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        String station = CcAccess.stationFilter(me, officeId, true);
        long now = System.currentTimeMillis();
        long f = bound(from, false, now - 7 * CcRules.DAY);
        long t = bound(to, true, now + 1);
        if (t <= f) throw new FieldValidationException("to", "The end must be after the start.");
        if (t - f > 366 * CcRules.DAY) throw new FieldValidationException("from", "Choose at most a year.");
        Criteria ic = Criteria.where("companyId").is(me.getCompanyId()).and("startedAt").gte(f).lt(t);
        if (station != null) ic = ic.and("officeId").is(station);
        List<CcInteraction> all = mongo.find(new Query(ic).with(Sort.by("startedAt")), CcInteraction.class);
        Criteria rc = Criteria.where("companyId").is(me.getCompanyId()).and("resolvedAt").gte(f).lt(t);
        if (station != null) rc = rc.and("officeId").is(station);
        List<CcTicket> resolved = mongo.find(new Query(rc), CcTicket.class);
        List<CcRules.Contact> contacts = contacts(all);
        String onlyAgent = CcAccess.isAgent(me) ? me.getUserId() : CcRules.blank(agentId) ? null : agentId;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", f);
        out.put("to", t);
        out.put("total", CcRules.kpisOf(contacts, resolved, qaTotals(me.getCompanyId(), station, f, t)));

        Map<String, String> names = new HashMap<>();
        all.forEach(i -> names.putIfAbsent(i.getAgentId(), i.getAgentName()));
        List<Map<String, Object>> agents = new ArrayList<>();
        for (String id : names.keySet()) {
            if (CcCore.SYSTEM_ID.equals(id)) continue;
            if (onlyAgent != null && !onlyAgent.equals(id)) continue;
            List<CcRules.Contact> mine = contacts.stream().filter(c -> id.equals(c.agentId())).toList();
            List<CcTicket> theirs = resolved.stream().filter(x -> id.equals(x.getAssignedToId())).toList();
            List<CcQaReview> qa = mongo.find(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("agentId").is(id).and("at").gte(f).lt(t)), CcQaReview.class);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("agentId", id);
            row.put("name", names.get(id));
            row.putAll(CcRules.kpisOf(mine, theirs, qa.stream().map(CcQaReview::getTotal).toList()));
            row.put("qaCount", qa.size());
            agents.add(row);
        }
        agents.sort(Comparator.comparing(m -> String.valueOf(m.get("name"))));
        out.put("agents", agents);

        List<CcInteraction> scoped = onlyAgent == null ? all : all.stream().filter(i -> onlyAgent.equals(i.getAgentId())).toList();
        Map<String, List<CcInteraction>> byDay = scoped.stream().collect(Collectors.groupingBy(i -> CcRules.ymd(i.getStartedAt()), java.util.TreeMap::new, Collectors.toList()));
        List<Map<String, Object>> days = new ArrayList<>();
        byDay.forEach((d, list) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", d);
            row.putAll(CcRules.kpisOf(contacts(list), List.of(), List.of()));
            days.add(row);
        });
        out.put("days", days);
        Map<String, Long> disp = scoped.stream().filter(i -> i.getDisposition() != null)
                .collect(Collectors.groupingBy(CcInteraction::getDisposition, LinkedHashMap::new, Collectors.counting()));
        out.put("dispositions", disp.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(e -> Map.of("disposition", e.getKey(), "label", CcRules.DISPOSITIONS.containsKey(e.getKey()) ? CcRules.DISPOSITIONS.get(e.getKey()).label() : e.getKey(), "count", e.getValue())).toList());
        Criteria oc = Criteria.where("companyId").is(me.getCompanyId()).and("openedAt").gte(f).lt(t);
        if (station != null) oc = oc.and("officeId").is(station);
        List<CcTicket> opened = mongo.find(new Query(oc), CcTicket.class);
        out.put("ticketCategories", opened.stream().collect(Collectors.groupingBy(x -> x.getCategory().name(), LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream().map(e -> Map.of("category", e.getKey(), "count", e.getValue())).toList());
        Map<String, Object> sla = new LinkedHashMap<>();
        sla.put("opened", opened.size());
        sla.put("resolved", resolved.size());
        sla.put("resolvedOnTime", resolved.stream().filter(x -> x.getResolveDueAt() != null && x.getResolvedAt() <= x.getResolveDueAt()).count());
        sla.put("respondedOnTime", opened.stream().filter(x -> x.getFirstResponseAt() != null && x.getFirstResponseDueAt() != null && x.getFirstResponseAt() <= x.getFirstResponseDueAt()).count());
        sla.put("breachedOpen", mongo.find(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("status").in(CcRules.ACTIVE_TICKET)
                .and("resolveDueAt").lt(now)), CcTicket.class).stream().filter(x -> station == null || station.equals(x.getOfficeId())).count());
        out.put("sla", sla);
        out.put("calls", callStats.stats(me.getCompanyId(), station, f, t, true));
        return out;
    }

    /** yyyy-mm-dd (the end date counts whole) or epoch ms. */
    static long bound(String v, boolean end, long fallback) {
        if (CcRules.blank(v)) return fallback;
        if (v.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            LocalDate d = LocalDate.parse(v);
            return (end ? d.plusDays(1) : d).atStartOfDay(CcRules.ZONE).toInstant().toEpochMilli();
        }
        Long l = CcRules.toLong(v);
        if (l == null) throw new FieldValidationException(end ? "to" : "from", "Use a date like 2026-12-01.");
        return l;
    }

    /** Interactions as KPI contacts, with each task call numbered in order (first-contact resolution). */
    List<CcRules.Contact> contacts(List<CcInteraction> list) {
        List<String> taskIds = list.stream().map(CcInteraction::getTaskId).filter(Objects::nonNull).distinct().toList();
        Map<String, List<Long>> callTimes = new HashMap<>();
        if (!taskIds.isEmpty()) {
            Query q = new Query(Criteria.where("taskId").in(taskIds).and("channel").is(Channel.CALL));
            q.fields().include("taskId").include("startedAt");
            for (CcInteraction i : mongo.find(q, CcInteraction.class)) callTimes.computeIfAbsent(i.getTaskId(), k -> new ArrayList<>()).add(i.getStartedAt());
            callTimes.values().forEach(l -> l.sort(Long::compare));
        }
        List<CcRules.Contact> out = new ArrayList<>();
        for (CcInteraction i : list) {
            int n = 1;
            if (i.getTaskId() != null && callTimes.containsKey(i.getTaskId())) n = (int) callTimes.get(i.getTaskId()).stream().filter(x -> x < i.getStartedAt()).count() + 1;
            out.add(new CcRules.Contact(i.getAgentId(), i.getTaskId(), i.getTaskKind(), i.getChannel() == Channel.CALL, i.isReached(),
                    i.getStartedAt(), i.getEndedAt(), i.getDisposition(), n));
        }
        return out;
    }

    private List<Integer> qaTotals(String companyId, String station, long f, long t) {
        Criteria c = Criteria.where("companyId").is(companyId).and("at").gte(f).lt(t);
        if (station != null) c = c.and("officeId").is(station);
        return mongo.find(new Query(c), CcQaReview.class).stream().map(CcQaReview::getTotal).toList();
    }

    static Map<TaskKind, Long> emptyCounts() {
        Map<TaskKind, Long> m = new EnumMap<>(TaskKind.class);
        for (TaskKind k : TaskKind.values()) m.put(k, 0L);
        return m;
    }

    static boolean active(TicketStatus s) { return CcRules.ACTIVE_TICKET.contains(s); }
}
