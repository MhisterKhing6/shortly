package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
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
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;

/** The queue: listing, atomic claims, manual tasks, cancelling (spec 4.2, 8). */
@Service
public class CcTaskService {

    private final CcCore core;
    private final MongoTemplate mongo;

    public CcTaskService(CcCore core) {
        this.core = core;
        this.mongo = core.mongo();
    }

    public record QueueView(List<CcTask> items, Map<TaskKind, Long> counts, long waiting, long mine) {}

    public QueueView queue(String officeId, String kind, boolean mineOnly) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        String station = CcAccess.stationFilter(me, officeId, s.isAgentsAllStations());
        long now = System.currentTimeMillis();
        Criteria c = Criteria.where("companyId").is(me.getCompanyId()).and("status").is(TaskStatus.OPEN);
        if (station != null) c = c.and("officeId").is(station);
        TaskKind k = CcRules.parseEnum(TaskKind.class, kind);
        List<CcTask> all = mongo.find(new Query(c).limit(2000), CcTask.class);
        Map<TaskKind, Long> counts = new EnumMap<>(TaskKind.class);
        for (TaskKind tk : TaskKind.values()) counts.put(tk, 0L);
        long mine = 0;
        for (CcTask t : all) {
            counts.merge(t.getKind(), 1L, Long::sum);
            if (Objects.equals(t.getClaimedById(), me.getUserId()) && CcRules.claimValid(t, now, s)) mine++;
        }
        List<CcTask> items = new ArrayList<>();
        for (CcTask t : all) {
            if (k != null && t.getKind() != k) continue;
            if (mineOnly && !Objects.equals(t.getClaimedById(), me.getUserId())) continue;
            decorate(t, me.getUserId(), now, s);
            items.add(t);
        }
        items.sort(queueOrder());
        long waiting = items.stream().filter(t -> !t.getWorkable()).count();
        return new QueueView(items, counts, waiting, mine);
    }

    static Comparator<CcTask> queueOrder() {
        return Comparator.<CcTask, Boolean>comparing(t -> !Boolean.TRUE.equals(t.getWorkable()))
                .thenComparing(t -> Boolean.TRUE.equals(t.getWorkable()) ? -t.getPriority().score() : 0)
                .thenComparing(t -> t.getNotBefore() == null ? 0L : t.getNotBefore())
                .thenComparing(t -> t.getDueAt() == null ? 0L : t.getDueAt());
    }

    public void decorate(CcTask t, String meId, long now, CcSettings s) {
        t.setPriority(CcRules.taskPriority(t, now));
        t.setWaitReason(CcRules.waitReason(t, meId, now, s));
        t.setWorkable(t.getWaitReason() == null);
    }

    /** Claims and returns the best workable item, or null. Atomic: two agents never get the same task. */
    public CcTask next(String officeId, String kind) {
        User me = CcAccess.caller();
        CcAgent agent = core.agentOrNull(me);
        if (agent != null && (agent.getStatus() == AgentStatus.BREAK || agent.getStatus() == AgentStatus.OFFLINE))
            throw CcAccess.conflict("You're on " + (agent.getStatus() == AgentStatus.BREAK ? "a break" : "offline") + ". Set yourself available first.");
        QueueView q = queue(officeId, kind, false);
        long now = System.currentTimeMillis();
        CcSettings s = core.settings(me.getCompanyId());
        List<CcTask> order = new ArrayList<>();
        for (CcTask t : q.items()) if (Objects.equals(t.getClaimedById(), me.getUserId()) && CcRules.claimValid(t, now, s) && t.getWorkable()) order.add(t);
        for (CcTask t : q.items()) if (t.getWorkable() && !order.contains(t)) order.add(t);
        for (CcTask t : order) {
            CcTask won = tryClaim(t.getId(), me, now, s);
            if (won != null) {
                onClaimed(me, won);
                decorate(won, me.getUserId(), now, s);
                return won;
            }
        }
        return null;
    }

    public CcTask claim(String id) {
        User me = CcAccess.caller();
        CcTask t = get(me, id);
        CcSettings s = core.settings(me.getCompanyId());
        long now = System.currentTimeMillis();
        CcTask won = tryClaim(id, me, now, s);
        if (won == null) {
            CcTask cur = mongo.findById(id, CcTask.class);
            if (cur == null || cur.getStatus() != TaskStatus.OPEN) throw CcAccess.conflict("This task is already finished.");
            throw CcAccess.conflict(cur.getClaimedByName() + " is working on this.");
        }
        onClaimed(me, won);
        decorate(won, me.getUserId(), now, s);
        return won;
    }

    private CcTask tryClaim(String id, User me, long now, CcSettings s) {
        long expired = now - s.getClaimMinutes() * CcRules.MIN;
        Criteria free = new Criteria().orOperator(Criteria.where("claimedById").is(null), Criteria.where("claimedById").is(me.getUserId()),
                Criteria.where("claimedAt").lt(expired));
        Query q = new Query(Criteria.where("_id").is(id).and("companyId").is(me.getCompanyId()).and("status").is(TaskStatus.OPEN).andOperator(free));
        Update u = new Update().set("claimedById", me.getUserId()).set("claimedByName", me.getName()).set("claimedAt", now);
        return mongo.findAndModify(q, u, FindAndModifyOptions.options().returnNew(true), CcTask.class);
    }

    private void onClaimed(User me, CcTask t) {
        if (!CcAccess.isAgent(me)) return;
        CcAgent a = core.agent(me);
        if (a.getCurrentCallId() != null && a.getStatus() == AgentStatus.ON_CALL) {
            core.mongo().updateFirst(new Query(Criteria.where("_id").is(a.getAgentId())), new Update().set("currentTaskId", t.getId()), CcAgent.class);
            return;
        }
        core.setStatus(me.getUserId(), AgentStatus.ON_CALL, null, me.getName(), new Update().set("currentTaskId", t.getId()));
    }

    public CcTask release(String id) {
        User me = CcAccess.caller();
        CcTask t = get(me, id);
        boolean mine = Objects.equals(t.getClaimedById(), me.getUserId());
        if (!mine && !CcAccess.isSupervisor(me)) throw CcAccess.forbidden("Only the person working on it or a supervisor can release it.");
        if (!mine) CcAccess.requireStation(me, t.getOfficeId());
        String holder = t.getClaimedById();
        CcTask out = mongo.findAndModify(new Query(Criteria.where("_id").is(id)),
                new Update().unset("claimedById").unset("claimedByName").unset("claimedAt"),
                FindAndModifyOptions.options().returnNew(true), CcTask.class);
        if (holder != null) freeAgent(holder, id, me.getName());
        return out;
    }

    /** The agent becomes AVAILABLE again, unless a call or its outcome still holds them. */
    public void freeAgent(String agentId, String taskId, String byName) {
        CcAgent a = mongo.findById(agentId, CcAgent.class);
        if (a == null) return;
        if (taskId != null && a.getCurrentTaskId() != null && !a.getCurrentTaskId().equals(taskId)) return;
        if (a.getCurrentCallId() != null) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(agentId)), new Update().unset("currentTaskId"), CcAgent.class);
            return;
        }
        if (a.getStatus() == AgentStatus.ON_CALL || a.getStatus() == AgentStatus.WRAP_UP)
            core.setStatus(agentId, AgentStatus.AVAILABLE, null, byName, new Update().unset("currentTaskId"));
        else
            mongo.updateFirst(new Query(Criteria.where("_id").is(agentId)), new Update().unset("currentTaskId"), CcAgent.class);
    }

    public record NewTask(String kind, String phone, String customerName, String parcelId, String ticketId, Long dueAt,
                          String reason, String officeId) {}

    public CcTask createManual(NewTask in) {
        User me = CcAccess.caller();
        Map<String, String> p = new LinkedHashMap<>();
        TaskKind kind = CcRules.parseEnum(TaskKind.class, in == null ? null : in.kind());
        if (kind != TaskKind.CALLBACK && kind != TaskKind.FOLLOW_UP) p.put("kind", "Choose a callback or a follow-up.");
        if (in == null || !CcRules.validGhanaPhone(in.phone())) p.put("phone", "Enter a valid Ghana phone number.");
        long now = System.currentTimeMillis();
        if (in == null || in.dueAt() == null || in.dueAt() <= now) p.put("dueAt", "Choose a time in the future.");
        if (!p.isEmpty()) throw new FieldValidationException(p);
        Parcel parcel = null;
        if (!CcRules.blank(in.parcelId())) {
            parcel = core.parcel(in.parcelId());
            if (parcel == null || !Objects.equals(parcel.getCompanyId(), me.getCompanyId())) throw new FieldValidationException("parcelId", "Parcel not found.");
        }
        String office = !CcRules.blank(in.officeId()) ? in.officeId() : parcel != null ? parcel.getOfficeId() : CcAccess.officeOf(me);
        CcAccess.requireStation(me, office);
        CcTask t = CcTask.builder().companyId(me.getCompanyId()).kind(kind).status(TaskStatus.OPEN)
                .parcelId(in.parcelId()).ticketId(CcRules.blank(in.ticketId()) ? null : in.ticketId())
                .customerName(in.customerName() != null ? in.customerName() : parcel == null ? null : parcel.getReceiverName())
                .phone(CcRules.normPhone(in.phone())).officeId(office).officeName(core.officeName(office))
                .reason(CcRules.blank(in.reason()) ? (kind == TaskKind.CALLBACK ? "Callback" : "Follow-up") : in.reason().trim())
                .createdAt(now).dueAt(in.dueAt()).notBefore(in.dueAt() - 5 * CcRules.MIN)
                .codAmount(parcel == null ? null : codOf(parcel)).build();
        return add(t);
    }

    public CcTask cancel(String id, String reason) {
        User me = CcAccess.supervisor();
        if (CcRules.blank(reason)) throw new FieldValidationException("reason", "Say why it's cancelled.");
        CcTask t = get(me, id);
        CcAccess.requireStation(me, t.getOfficeId());
        if (t.getStatus() != TaskStatus.OPEN) throw CcAccess.conflict("This task is already finished.");
        CcTask out = mongo.findAndModify(new Query(Criteria.where("_id").is(id).and("status").is(TaskStatus.OPEN)),
                new Update().set("status", TaskStatus.CANCELLED).set("doneAt", System.currentTimeMillis())
                        .set("doneByName", me.getName() + ": " + reason.trim()).unset("claimedById").unset("claimedByName").unset("claimedAt"),
                FindAndModifyOptions.options().returnNew(true), CcTask.class);
        if (out == null) throw CcAccess.conflict("This task is already finished.");
        if (t.getClaimedById() != null) freeAgent(t.getClaimedById(), id, me.getName());
        return out;
    }

    public CcTask get(User me, String id) {
        CcTask t = mongo.findById(id, CcTask.class);
        if (t == null) throw CcAccess.notFound("Task not found");
        CcAccess.requireCompany(me, t.getCompanyId(), "Task");
        return t;
    }

    // ---------------- Used by outcomes, tickets and jobs ----------------

    /**
     * Adds a task, unless one with the same source exists, or an open one of the same kind for the same parcel
     * (spec 5: never a second open task of the same kind for the same parcel). Returns the task kept.
     */
    public CcTask add(CcTask t) {
        if (t.getSourceKey() != null) {
            CcTask same = mongo.findOne(new Query(Criteria.where("companyId").is(t.getCompanyId()).and("sourceKey").is(t.getSourceKey())), CcTask.class);
            if (same != null) return same;
        }
        if (t.getParcelId() != null && t.getKind() != TaskKind.CALLBACK) {
            CcTask open = mongo.findOne(new Query(Criteria.where("companyId").is(t.getCompanyId()).and("parcelId").is(t.getParcelId())
                    .and("kind").is(t.getKind()).and("status").is(TaskStatus.OPEN)), CcTask.class);
            if (open != null) return open;
        }
        if (t.getCreatedAt() == null) t.setCreatedAt(System.currentTimeMillis());
        if (t.getDueAt() == null) t.setDueAt(t.getCreatedAt());
        if (t.getStatus() == null) t.setStatus(TaskStatus.OPEN);
        if (t.getOfficeName() == null && t.getOfficeId() != null) t.setOfficeName(core.officeName(t.getOfficeId()));
        return mongo.insert(t);
    }

    /** Closes open tasks matching the filter; returns how many. */
    public long close(Criteria filter, String byName) {
        long now = System.currentTimeMillis();
        List<CcTask> open = mongo.find(new Query(filter.and("status").is(TaskStatus.OPEN)), CcTask.class);
        for (CcTask t : open) {
            CcTask done = mongo.findAndModify(new Query(Criteria.where("_id").is(t.getId()).and("status").is(TaskStatus.OPEN)),
                    new Update().set("status", TaskStatus.DONE).set("doneAt", now).set("doneByName", byName)
                            .unset("claimedById").unset("claimedByName").unset("claimedAt"),
                    FindAndModifyOptions.options().returnNew(true), CcTask.class);
            if (done != null && t.getClaimedById() != null) freeAgent(t.getClaimedById(), t.getId(), byName);
        }
        return open.size();
    }

    public long closeForParcel(String companyId, String parcelId, List<TaskKind> kinds, String exceptTaskId, String byName) {
        if (parcelId == null) return 0;
        Criteria c = Criteria.where("companyId").is(companyId).and("parcelId").is(parcelId).and("kind").in(kinds);
        if (exceptTaskId != null) c = c.and("_id").ne(exceptTaskId);
        return close(c, byName);
    }

    public long closeForTicket(String companyId, String ticketId, String exceptTaskId, String byName) {
        Criteria c = Criteria.where("companyId").is(companyId).and("ticketId").is(ticketId).and("kind").is(TaskKind.TICKET);
        if (exceptTaskId != null) c = c.and("_id").ne(exceptTaskId);
        return close(c, byName);
    }

    public List<CcTask> openForPhone(String companyId, String phone) {
        return mongo.find(new Query(Criteria.where("companyId").is(companyId).and("status").is(TaskStatus.OPEN)
                .and("phone").is(CcRules.normPhone(phone))).with(Sort.by("dueAt")), CcTask.class);
    }

    public static Double codOf(Parcel p) {
        if (!p.isPOD() || p.isPodCollected()) return null;
        double v = p.getItemCost() + p.getDeliveryCost();
        return v > 0 ? v : null;
    }
}
