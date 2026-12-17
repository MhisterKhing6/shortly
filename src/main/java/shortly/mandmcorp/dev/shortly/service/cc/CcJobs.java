package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.ParcelStatus;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcAgent;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.AgentStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.SlaState;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;

/** The contact centre's 5-minute job (spec 5). Every step is idempotent, so a missed or doubled run is harmless. */
@Component
@Slf4j
public class CcJobs {

    private final CcCore core;
    private final CcTaskService tasks;
    private final CcParcelSync sync;
    private final MongoTemplate mongo;

    public CcJobs(CcCore core, CcTaskService tasks, CcParcelSync sync) {
        this.core = core;
        this.tasks = tasks;
        this.sync = sync;
        this.mongo = core.mongo();
    }

    @Scheduled(fixedDelayString = "${shortly.cc.job-delay-ms:300000}", initialDelayString = "${shortly.cc.job-initial-delay-ms:60000}")
    public void run() {
        long now = System.currentTimeMillis();
        Map<String, CcSettings> settings = new HashMap<>();
        step("parcel sweep", () -> sweepParcels(now));
        step("storage reminders", () -> storageReminders(now, settings));
        step("follow-ups", () -> followUps(now, settings));
        step("ticket deadlines", () -> ticketDeadlines(now));
        step("close tickets", () -> closeResolved(now));
        step("expire claims", () -> expireClaims(now, settings));
    }

    private static void step(String name, Runnable r) {
        try { r.run(); } catch (RuntimeException e) { log.warn("Contact centre job step '{}' failed: {}", name, e.getMessage()); }
    }

    private CcSettings settingsOf(Map<String, CcSettings> cache, String companyId) {
        return cache.computeIfAbsent(CcCore.key(companyId), k -> core.settings(companyId));
    }

    /** Parcels changed by updates that fire no save event. */
    void sweepParcels(long now) {
        List<Parcel> changed = mongo.find(new Query(Criteria.where("updatedAt").gte(now - 15 * CcRules.MIN)).limit(5000), Parcel.class);
        changed.forEach(p -> { try { sync.sync(p); } catch (RuntimeException e) { log.debug("sync {}: {}", p.getParcelId(), e.getMessage()); } });
    }

    /** A pickup parcel on the shelf for storageReminderDays days. */
    void storageReminders(long now, Map<String, CcSettings> cache) {
        Query q = new Query(Criteria.where("homeDelivery").is(false).and("pickedUp").is(false).and("isDelivered").is(false)
                .and("parcelStatus").ne(ParcelStatus.REVERSED).and("createdAt").gte(now - 30 * CcRules.DAY).lte(now - CcRules.DAY)).limit(5000);
        for (Parcel p : mongo.find(q, Parcel.class)) {
            if (!sync.enabled(p.getCompanyId())) continue;
            CcSettings s = settingsOf(cache, p.getCompanyId());
            if (p.getCreatedAt() > now - s.getStorageReminderDays() * CcRules.DAY) continue;
            if (CcRules.normPhone(p.getRecieverPhoneNumber()) == null) continue;
            tasks.add(sync.base(p, TaskKind.STORAGE_REMINDER, "On the shelf for " + s.getStorageReminderDays() + " days", "STORAGE_REMINDER:" + p.getParcelId() + ":shelf"));
        }
    }

    /** Delivered parcels, 2 hours on: always for pay-on-delivery, else a share chosen at random. */
    void followUps(long now, Map<String, CcSettings> cache) {
        Query q = new Query(Criteria.where("isDelivered").is(true).and("updatedAt").gte(now - 26 * CcRules.HOUR).lte(now - 2 * CcRules.HOUR)).limit(5000);
        for (Parcel p : mongo.find(q, Parcel.class)) {
            if (!sync.enabled(p.getCompanyId())) continue;
            CcSettings s = settingsOf(cache, p.getCompanyId());
            if (!p.isPOD() && !CcRules.inShare(p.getParcelId(), s.getFollowUpSharePct())) continue;
            if (CcRules.normPhone(p.getRecieverPhoneNumber()) == null) continue;
            CcTask t = sync.base(p, TaskKind.FOLLOW_UP, p.isPOD() ? "Pay-on-delivery parcel delivered: check all is well" : "Delivered: check all is well",
                    "FOLLOW_UP:" + p.getParcelId());
            t.setCodAmount(null);
            t.setDueAt(p.getUpdatedAt() + 2 * CcRules.HOUR);
            tasks.add(t);
        }
    }

    void ticketDeadlines(long now) {
        List<CcTicket> active = mongo.find(new Query(Criteria.where("status").in(CcRules.ACTIVE_TICKET)), CcTicket.class);
        for (CcTicket t : active) {
            SlaState st = CcRules.slaState(t, now);
            if (st == SlaState.AT_RISK && mark(t, "AT_RISK") && t.getAssignedToId() != null) {
                User owner = core.user(t.getAssignedToId());
                if (owner != null) core.tellStaff(List.of(owner), "Complaint " + t.getRef() + " is close to its deadline (" + CcRules.hhmm(t.getResolveDueAt()) + ").");
            }
            if (st == SlaState.BREACHED && mark(t, "BREACHED")) {
                core.tellStaff(core.supervisorsToTell(t.getCompanyId(), t.getOfficeId()), "Complaint " + t.getRef() + " has missed its deadline: " + t.getSummary());
            }
            if (t.getPriority() == TicketPriority.URGENT && CcRules.responseOverdue(t, now) && mark(t, "FIRST_RESPONSE")) {
                core.tellStaff(core.supervisorsToTell(t.getCompanyId(), t.getOfficeId()), "Urgent complaint " + t.getRef() + " has had no first response yet.");
            }
        }
    }

    /** Records that an alert went out; false when it already had. Conditional, so two instances never both send. */
    private boolean mark(CcTicket t, String alert) {
        return mongo.updateFirst(new Query(Criteria.where("_id").is(t.getId()).and("alertsSent").ne(alert)),
                new Update().addToSet("alertsSent", alert), CcTicket.class).getModifiedCount() > 0;
    }

    void closeResolved(long now) {
        mongo.updateMulti(new Query(Criteria.where("status").is(TicketStatus.RESOLVED).and("resolvedAt").lt(now - CcRules.REOPEN_DAYS * CcRules.DAY)),
                new Update().set("status", TicketStatus.CLOSED).set("closedAt", now).set("updatedAt", now), CcTicket.class);
    }

    void expireClaims(long now, Map<String, CcSettings> cache) {
        List<CcTask> claimed = mongo.find(new Query(Criteria.where("status").is(TaskStatus.OPEN).and("claimedById").ne(null)
                .and("claimedAt").lt(now - 5 * CcRules.MIN)), CcTask.class);
        for (CcTask t : claimed) {
            CcSettings s = settingsOf(cache, t.getCompanyId());
            if (now - t.getClaimedAt() < s.getClaimMinutes() * CcRules.MIN) continue;
            mongo.updateFirst(new Query(Criteria.where("_id").is(t.getId()).and("claimedAt").is(t.getClaimedAt())),
                    new Update().unset("claimedById").unset("claimedByName").unset("claimedAt"), CcTask.class);
        }
        // Agents left ON_CALL for over an hour without a live call go back to AVAILABLE.
        for (CcAgent a : mongo.find(new Query(Criteria.where("status").is(AgentStatus.ON_CALL).and("since").lt(now - CcRules.HOUR)), CcAgent.class)) {
            if (a.getCurrentCallId() != null) {
                CcCall c = mongo.findById(a.getCurrentCallId(), CcCall.class);
                if (c != null && CcRules.LIVE_STATUSES.contains(c.getStatus())) continue;
                if (c != null && c.getInteractionId() == null) {
                    core.setStatus(a.getAgentId(), AgentStatus.WRAP_UP, null, CcCore.SYSTEM_NAME, null);
                    continue;
                }
            }
            core.setStatus(a.getAgentId(), AgentStatus.AVAILABLE, "Set available after an hour with no call.", CcCore.SYSTEM_NAME,
                    new Update().unset("currentTaskId").unset("currentCallId"));
        }
    }
}
