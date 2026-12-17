package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.EscalatedTo;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.SlaState;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketCategory;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketChannel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketPriority;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcInteraction;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcCallLinker;

/** Complaints (spec 4.4). Notes are the audit trail: status, priority, owner and escalation changes add one. */
@Service
public class CcTicketService {

    private final CcCore core;
    private final CcTaskService tasks;
    private final CcCallLinker calls;
    private final MongoTemplate mongo;

    public CcTicketService(CcCore core, CcTaskService tasks, CcCallLinker calls) {
        this.core = core;
        this.tasks = tasks;
        this.calls = calls;
        this.mongo = core.mongo();
    }

    // ---------------- Reading ----------------

    public List<CcTicket> list(String status, boolean mine, String category, String officeId, String q) {
        User me = CcAccess.caller();
        CcSettings s = core.settings(me.getCompanyId());
        String station = CcAccess.stationFilter(me, officeId, s.isAgentsAllStations());
        Criteria c = Criteria.where("companyId").is(me.getCompanyId());
        if (station != null) c = c.and("officeId").is(station);
        if ("ACTIVE".equalsIgnoreCase(status)) c = c.and("status").in(CcRules.ACTIVE_TICKET);
        else if (!CcRules.blank(status)) {
            TicketStatus st = CcRules.parseEnum(TicketStatus.class, status);
            if (st == null) throw CcAccess.bad("Unknown status.");
            c = c.and("status").is(st);
        }
        if (mine) c = c.and("assignedToId").is(me.getUserId());
        TicketCategory cat = CcRules.parseCategory(category);
        if (cat != null) c = c.and("category").is(cat);
        if (!CcRules.blank(q)) {
            String rx = Pattern.quote(q.trim());
            List<Criteria> or = new ArrayList<>(List.of(Criteria.where("ref").regex(rx, "i"), Criteria.where("customerName").regex(rx, "i"),
                    Criteria.where("parcelId").regex(rx, "i")));
            String ph = CcRules.normPhone(q);
            if (ph != null && ph.replaceAll("\\D", "").length() >= 4) or.add(Criteria.where("phone").regex(Pattern.quote(ph.replaceAll("^0", ""))));
            c = c.andOperator(new Criteria().orOperator(or.toArray(new Criteria[0])));
        }
        List<CcTicket> out = mongo.find(new Query(c).limit(500), CcTicket.class);
        long now = System.currentTimeMillis();
        out.forEach(t -> t.setSlaState(CcRules.slaState(t, now)));
        out.sort(Comparator.<CcTicket, Boolean>comparing(t -> t.getSlaState() != SlaState.BREACHED)
                .thenComparing(t -> t.getResolveDueAt() == null ? Long.MAX_VALUE : t.getResolveDueAt()));
        return out;
    }

    public record TicketDetail(@JsonUnwrapped CcTicket ticket, List<CcInteraction> interactions) {}

    public TicketDetail detail(String id) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        t.setSlaState(CcRules.slaState(t, System.currentTimeMillis()));
        List<CcInteraction> list = mongo.find(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("ticketId").is(id))
                .with(Sort.by(Sort.Direction.DESC, "startedAt")), CcInteraction.class);
        return new TicketDetail(t, list);
    }

    public CcTicket get(User me, String id) {
        CcTicket t = mongo.findById(id, CcTicket.class);
        if (t == null) throw CcAccess.notFound("Ticket not found");
        CcAccess.requireCompany(me, t.getCompanyId(), "Ticket");
        CcAccess.requireStation(me, t.getOfficeId());
        return t;
    }

    // ---------------- Opening ----------------

    public record NewTicket(String category, String priority, String summary, String parcelId, String customerName, String phone,
                            String channel, String officeId) {}

    public record Opened(CcTicket ticket, List<Map<String, Object>> created) {}

    public CcTicket create(NewTicket in) {
        User me = CcAccess.caller();
        Map<String, String> p = CcRules.ticketProblems(in == null ? null : in.category(), in == null ? null : in.priority(),
                in == null ? null : in.summary(), in == null ? null : in.phone(), in == null ? null : in.parcelId(), in == null ? null : in.channel());
        if (!p.isEmpty()) throw new FieldValidationException(p);
        Opened o = core.inTransaction(() -> open(me, in, null));
        return o.ticket();
    }

    /** Opens a ticket (also from outcomes). Must run inside the caller's transaction when there is one. */
    public Opened open(User me, NewTicket in, Long now0) {
        long now = now0 == null ? System.currentTimeMillis() : now0;
        CcSettings s = core.settings(me.getCompanyId());
        Parcel parcel = null;
        if (!CcRules.blank(in.parcelId())) {
            parcel = core.parcel(in.parcelId());
            if (parcel == null || !Objects.equals(parcel.getCompanyId(), me.getCompanyId())) throw new FieldValidationException("parcelId", "Parcel not found.");
        }
        TicketCategory cat = CcRules.parseCategory(in.category());
        TicketPriority pr = CcRules.parseEnum(TicketPriority.class, in.priority());
        if (pr == null) pr = CcRules.CATEGORY_PRIORITY.get(cat);
        TicketChannel ch = CcRules.parseEnum(TicketChannel.class, in.channel());
        if (ch == null) ch = TicketChannel.CALL;
        String office = parcel != null && parcel.getOfficeId() != null ? parcel.getOfficeId()
                : !CcRules.blank(in.officeId()) ? in.officeId() : CcAccess.officeOf(me);
        String phone = !CcRules.blank(in.phone()) ? in.phone() : parcel == null ? null : parcel.getRecieverPhoneNumber();
        String name = !CcRules.blank(in.customerName()) ? in.customerName() : parcel == null ? null : parcel.getReceiverName();
        CcRules.Deadlines d = CcRules.ticketDeadlines(pr, now, s);
        boolean spoke = ch == TicketChannel.CALL || ch == TicketChannel.INBOUND_CALL;
        CcTicket t = CcTicket.builder().companyId(me.getCompanyId())
                .ref("CC-" + core.nextSeq("ticket", me.getCompanyId(), 1000))
                .category(cat).priority(pr).status(TicketStatus.OPEN).summary(in.summary().trim()).parcelId(in.parcelId())
                .customerName(name).phone(CcRules.normPhone(phone)).channel(ch).officeId(office).officeName(core.officeName(office))
                .openedAt(now).openedById(me.getUserId()).openedByName(me.getName())
                .firstResponseDueAt(d.firstResponseDueAt()).resolveDueAt(d.resolveDueAt())
                .firstResponseAt(spoke ? now : null).updatedAt(now).build();
        List<Map<String, Object>> created = new ArrayList<>();
        t.getNotes().add(note(now, me.getName(), "Opened: " + CcRules.cap(cat.name().replace('_', ' ')) + ", " + pr.name().toLowerCase() + " priority.", true));
        if (CcRules.STATION_CATEGORIES.contains(cat)) {
            t.setEscalatedTo(EscalatedTo.STATION);
            t.setEscalationReason("Goes to the station for this kind of complaint.");
            t.setStatus(TicketStatus.WAITING_STATION);
            t.getNotes().add(note(now, CcCore.SYSTEM_NAME, "Sent to the station manager.", true));
        }
        t = mongo.insert(t);
        created.add(line("TICKET", t.getId(), "Complaint " + t.getRef() + " opened"));
        if (t.getEscalatedTo() == EscalatedTo.STATION) {
            core.tellStaff(core.supervisorsToTell(me.getCompanyId(), office), "Complaint " + t.getRef() + " (" + cat.name().replace('_', ' ').toLowerCase()
                    + ") needs the station: " + t.getSummary());
        }
        if (spoke && t.getPhone() != null) {
            Map<String, String> v = core.values(parcel, office, name);
            v.put("ticketRef", t.getRef());
            CcCore.Sent sent = core.sendSystem(me.getCompanyId(), "tpl-ticket", t.getPhone(), v, t.getParcelId(), t.getId(), null, office, name);
            if (sent != null) created.add(line("SMS", sent.interactionId(), "Ticket reference SMS sent"));
        }
        if (t.getFirstResponseAt() == null) {
            CcTask task = tasks.add(ticketTask(t, d.firstResponseDueAt(), "New complaint: " + shorten(t.getSummary())));
            created.add(line("TASK", task.getId(), "Added to the queue to answer by " + CcRules.hhmm(d.firstResponseDueAt())));
        }
        return new Opened(t, created);
    }

    CcTask ticketTask(CcTicket t, long dueAt, String reason) {
        return CcTask.builder().companyId(t.getCompanyId()).kind(TaskKind.TICKET).status(TaskStatus.OPEN).ticketId(t.getId())
                .parcelId(t.getParcelId()).customerName(t.getCustomerName()).phone(t.getPhone()).officeId(t.getOfficeId())
                .officeName(t.getOfficeName()).reason(reason).dueAt(dueAt).ticketPriority(t.getPriority()).build();
    }

    // ---------------- Notes ----------------

    public record NoteInput(String text, Boolean internal, Boolean contacted, String callId) {}

    public CcTicket addNote(String id, NoteInput in) {
        User me = CcAccess.caller();
        if (in == null || CcRules.blank(in.text())) throw new FieldValidationException("text", "Write the note.");
        CcTicket t = get(me, id);
        CcCall call = calls.check(me, in.callId());
        boolean contacted = Boolean.TRUE.equals(in.contacted());
        return core.inTransaction(() -> {
            long now = System.currentTimeMillis();
            CcTicket cur = mongo.findById(id, CcTicket.class);
            if (contacted) {
                cur.getNotes().add(note(now, me.getName(), "Spoke to the customer: " + in.text().trim(), false));
                if (cur.getFirstResponseAt() == null) cur.setFirstResponseAt(now);
                if (cur.getStatus() == TicketStatus.WAITING_CUSTOMER) cur.setStatus(TicketStatus.OPEN);
            } else {
                cur.getNotes().add(note(now, me.getName(), in.text().trim(), in.internal() == null || in.internal()));
            }
            cur.setUpdatedAt(now);
            mongo.save(cur);
            if (contacted || call != null) {
                long[] times = call == null ? new long[] { now, now } : CcRules.callTimes(call);
                CcInteraction i = mongo.insert(CcInteraction.builder().companyId(me.getCompanyId()).direction(Direction.OUTBOUND).channel(Channel.CALL)
                        .ticketId(id).parcelId(cur.getParcelId()).phone(cur.getPhone()).customerName(cur.getCustomerName()).officeId(cur.getOfficeId())
                        .agentId(me.getUserId()).agentName(me.getName()).startedAt(times[0]).endedAt(times[1])
                        .disposition(contacted ? "TICKET_UPDATE" : "NO_ANSWER").notes(in.text().trim()).reached(contacted)
                        .callId(call == null ? null : call.getId()).answered(call == null ? null : call.getAnsweredAt() != null)
                        .talkSeconds(call == null ? null : call.getTalkSeconds()).recordingAvailable(call != null && call.isRecordingAvailable())
                        .recordingConsent(call == null ? null : call.getRecordingConsent())
                        .outcomeMismatch(call != null && !contacted && CcRules.outcomeMismatch(call.getAnsweredAt() != null, call.getTalkSeconds(), "NO_ANSWER"))
                        .build());
                calls.attach(call, i.getId());
                if (call != null) tasks.freeAgent(me.getUserId(), null, me.getName());
            }
            if (contacted) tasks.closeForTicket(me.getCompanyId(), id, null, me.getName());
            return cur;
        });
    }

    // ---------------- Changes ----------------

    public CcTicket assign(String id, String agentId) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        if (!CcAccess.isSupervisor(me) && agentId != null && !agentId.equals(me.getUserId()))
            throw CcAccess.forbidden("You can only take a ticket yourself. Ask a supervisor to assign it to someone else.");
        if (!CcAccess.isSupervisor(me) && agentId == null && !Objects.equals(t.getAssignedToId(), me.getUserId()))
            throw CcAccess.forbidden("Only a supervisor can take a ticket off someone else.");
        User to = null;
        if (agentId != null) {
            to = core.user(agentId);
            if (to == null || !Objects.equals(to.getCompanyId(), me.getCompanyId())
                    || !(to.getRole() == UserRole.CALLCENTER || to.getRole() == UserRole.MANAGER || to.getRole() == UserRole.ADMIN))
                throw new FieldValidationException("agentId", "Choose someone from the contact centre.");
        }
        long now = System.currentTimeMillis();
        t.setAssignedToId(to == null ? null : to.getUserId());
        t.setAssignedToName(to == null ? null : to.getName());
        t.getNotes().add(note(now, me.getName(), to == null ? "Unassigned." : "Assigned to " + to.getName() + ".", true));
        t.setUpdatedAt(now);
        return mongo.save(t);
    }

    public CcTicket setStatus(String id, String status) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        TicketStatus to = CcRules.parseEnum(TicketStatus.class, status);
        if (to != TicketStatus.OPEN && to != TicketStatus.WAITING_CUSTOMER && to != TicketStatus.WAITING_STATION)
            throw new FieldValidationException("status", "Use escalate, resolve or reopen for that.");
        if (t.getStatus() == TicketStatus.RESOLVED || t.getStatus() == TicketStatus.CLOSED)
            throw CcAccess.conflict("This ticket is " + t.getStatus().name().toLowerCase() + ". Reopen it first.");
        if (t.getStatus() == to) return t;
        long now = System.currentTimeMillis();
        t.getNotes().add(note(now, me.getName(), "Status: " + label(t.getStatus()) + " → " + label(to) + ".", true));
        t.setStatus(to);
        t.setUpdatedAt(now);
        return mongo.save(t);
    }

    public CcTicket setPriority(String id, String priority, String reason) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        TicketPriority to = CcRules.parseEnum(TicketPriority.class, priority);
        if (to == null) throw new FieldValidationException("priority", "Choose a priority.");
        if (!CcRules.ACTIVE_TICKET.contains(t.getStatus())) throw CcAccess.conflict("This ticket is already resolved.");
        if (t.getPriority() == to) return t;
        CcSettings s = core.settings(me.getCompanyId());
        CcRules.Deadlines d = CcRules.ticketDeadlines(to, t.getOpenedAt(), s);
        long firstDue = d.firstResponseDueAt();
        Long answered = t.getFirstResponseAt();
        if (answered != null && t.getFirstResponseDueAt() != null && answered <= t.getFirstResponseDueAt() && firstDue < answered) firstDue = answered;
        long now = System.currentTimeMillis();
        t.getNotes().add(note(now, me.getName(), "Priority: " + t.getPriority().name().toLowerCase() + " → " + to.name().toLowerCase()
                + (CcRules.blank(reason) ? "." : ". " + reason.trim()), true));
        t.setPriority(to);
        t.setFirstResponseDueAt(firstDue);
        t.setResolveDueAt(d.resolveDueAt());
        t.setUpdatedAt(now);
        t.getAlertsSent().clear();
        CcTicket saved = mongo.save(t);
        final long due = firstDue;
        mongo.updateMulti(new Query(Criteria.where("ticketId").is(id).and("kind").is(TaskKind.TICKET).and("status").is(TaskStatus.OPEN)),
                new org.springframework.data.mongodb.core.query.Update().set("ticketPriority", to).set("dueAt", due), CcTask.class);
        return saved;
    }

    public CcTicket escalate(String id, String to, String reason) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        EscalatedTo target = CcRules.parseEnum(EscalatedTo.class, to);
        Map<String, String> p = new LinkedHashMap<>();
        if (target == null) p.put("to", "Choose the station or HQ.");
        if (CcRules.blank(reason)) p.put("reason", "Say why it needs escalating.");
        if (!p.isEmpty()) throw new FieldValidationException(p);
        if (!CcRules.ACTIVE_TICKET.contains(t.getStatus())) throw CcAccess.conflict("This ticket is already resolved.");
        long now = System.currentTimeMillis();
        t.setEscalatedTo(target);
        t.setEscalationReason(reason.trim());
        t.setStatus(target == EscalatedTo.STATION ? TicketStatus.WAITING_STATION : TicketStatus.ESCALATED);
        t.getNotes().add(note(now, me.getName(), "Escalated to " + (target == EscalatedTo.STATION ? "the station" : "HQ") + ": " + reason.trim(), true));
        t.setUpdatedAt(now);
        CcTicket saved = mongo.save(t);
        core.tellStaff(core.supervisorsToTell(me.getCompanyId(), target == EscalatedTo.STATION ? t.getOfficeId() : null),
                "Complaint " + t.getRef() + " escalated to " + (target == EscalatedTo.STATION ? "your station" : "HQ") + ": " + reason.trim());
        return saved;
    }

    public record ResolveInput(String code, String note, Double compensationAmount) {}

    public CcTicket resolve(String id, ResolveInput in) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        if (!CcRules.ACTIVE_TICKET.contains(t.getStatus())) throw CcAccess.conflict("This ticket is already resolved.");
        boolean contacted = t.getFirstResponseAt() != null
                || mongo.exists(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("ticketId").is(id).and("channel").is(Channel.CALL)), CcInteraction.class);
        Map<String, String> p = CcRules.resolveProblems(t, in == null ? null : in.code(), in == null ? null : in.note(),
                in == null ? null : in.compensationAmount(), CcAccess.isSupervisor(me), contacted);
        if (!p.isEmpty()) throw new FieldValidationException(p);
        CcSettings s = core.settings(me.getCompanyId());
        return core.inTransaction(() -> {
            long now = System.currentTimeMillis();
            CcTicket cur = mongo.findById(id, CcTicket.class);
            if (!CcRules.ACTIVE_TICKET.contains(cur.getStatus())) throw CcAccess.conflict("This ticket is already resolved.");
            cur.setStatus(TicketStatus.RESOLVED);
            cur.setResolvedAt(now);
            cur.setResolutionCode(in.code());
            cur.setResolutionNote(in.note().trim());
            if (CcRules.MONEY_RESOLUTIONS.contains(in.code())) {
                cur.setCompensationAmount(in.compensationAmount());
                cur.setCompensationApprovedByName(me.getName());
            }
            cur.getNotes().add(note(now, me.getName(), "Resolved (" + CcRules.RESOLUTION_LABEL.get(in.code()) + "): " + in.note().trim(), false));
            boolean csat = s.isCsatEnabled() && !"DUPLICATE".equals(in.code()) && cur.getPhone() != null;
            if (csat) cur.setCsatSentAt(now);
            cur.setUpdatedAt(now);
            mongo.save(cur);
            tasks.close(Criteria.where("companyId").is(me.getCompanyId()).and("ticketId").is(id), me.getName());
            if (csat) {
                Map<String, String> v = core.values(core.parcel(cur.getParcelId()), cur.getOfficeId(), cur.getCustomerName());
                v.put("ticketRef", cur.getRef());
                core.sendSystem(me.getCompanyId(), "tpl-csat", cur.getPhone(), v, cur.getParcelId(), id, null, cur.getOfficeId(), cur.getCustomerName());
            }
            return cur;
        });
    }

    public CcTicket reopen(String id, String reason) {
        User me = CcAccess.caller();
        if (CcRules.blank(reason)) throw new FieldValidationException("reason", "Say why it's reopened.");
        CcTicket t = get(me, id);
        if (t.getStatus() == TicketStatus.CLOSED)
            throw CcAccess.conflict("This ticket is closed. Open a new ticket and mention " + t.getRef() + ".");
        if (t.getStatus() != TicketStatus.RESOLVED) throw CcAccess.conflict("Only a resolved ticket can be reopened.");
        CcSettings s = core.settings(me.getCompanyId());
        return core.inTransaction(() -> {
            long now = System.currentTimeMillis();
            CcRules.Deadlines d = CcRules.ticketDeadlines(t.getPriority(), now, s);
            t.setStatus(TicketStatus.OPEN);
            t.setReopenedCount(t.getReopenedCount() + 1);
            t.setResolveDueAt(d.resolveDueAt());
            t.setResolvedAt(null);
            t.setCsat(null);
            t.setCsatSentAt(null);
            t.getAlertsSent().clear();
            t.getNotes().add(note(now, me.getName(), "Reopened: " + reason.trim(), true));
            t.setUpdatedAt(now);
            mongo.save(t);
            tasks.add(ticketTask(t, Math.min(d.firstResponseDueAt(), d.resolveDueAt()), "Reopened: " + shorten(reason.trim())));
            return t;
        });
    }

    public CcTicket csat(String id, int score, String comment) {
        User me = CcAccess.caller();
        CcTicket t = get(me, id);
        return recordCsat(t, score, comment, me.getName());
    }

    /** Also used for SMS replies "1"–"5". */
    public CcTicket recordCsat(CcTicket t, int score, String comment, String byName) {
        if (score < 1 || score > 5) throw new FieldValidationException("score", "Choose 1 to 5.");
        if (t.getStatus() != TicketStatus.RESOLVED && t.getStatus() != TicketStatus.CLOSED)
            throw CcAccess.conflict("Satisfaction is recorded once the ticket is resolved.");
        long now = System.currentTimeMillis();
        t.setCsat(CcTicket.Csat.builder().score(score).comment(CcRules.blank(comment) ? null : comment.trim()).at(now).build());
        t.getNotes().add(note(now, byName, "Customer satisfaction: " + score + "/5" + (CcRules.blank(comment) ? "" : " — " + comment.trim()), true));
        if (score <= 2) t.getNotes().add(note(now, CcCore.SYSTEM_NAME, "Low score: a supervisor should review this ticket.", true));
        t.setUpdatedAt(now);
        return mongo.save(t);
    }

    // ---------------- Helpers ----------------

    public static CcTicket.Note note(long at, String by, String text, boolean internal) {
        return CcTicket.Note.builder().at(at).byName(by).text(text).internal(internal).build();
    }

    public static Map<String, Object> line(String kind, String id, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        if (id != null) m.put("id", id);
        m.put("text", text);
        return m;
    }

    static String label(TicketStatus s) {
        return s.name().replace('_', ' ').toLowerCase();
    }

    static String shorten(String s) {
        return s == null ? "" : s.length() <= 80 ? s : s.substring(0, 77) + "…";
    }
}
