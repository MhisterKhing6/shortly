package shortly.mandmcorp.dev.shortly.service.cc;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.enums.CallCenterCallOutCome;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Direction;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.EscalatedTo;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketChannel;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TicketStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcInteraction;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.model.cc.CcTicket;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcCallLinker;

/**
 * Saving a call outcome and applying what it does (spec 3, reference: applyOutcome in the mock). Task,
 * ticket and parcel changes happen in one transaction; SMS go after commit.
 */
@Service
public class CcOutcomeService {

    private final CcCore core;
    private final CcTaskService tasks;
    private final CcTicketService tickets;
    private final CcCallLinker calls;
    private final MongoTemplate mongo;

    public CcOutcomeService(CcCore core, CcTaskService tasks, CcTicketService tickets, CcCallLinker calls) {
        this.core = core;
        this.tasks = tasks;
        this.tickets = tickets;
        this.calls = calls;
        this.mongo = core.mongo();
    }

    public record AttemptInput(Long startedAt, Long endedAt, String disposition, Map<String, Object> fields, String notes,
                               String complaintCategory, String phoneUsed, String callId) {}

    public record InboundInput(String phone, String customerName, String parcelId, String ticketId, Long startedAt, Long endedAt,
                               String disposition, Map<String, Object> fields, String notes, String complaintCategory, String callId) {}

    public record AttemptResult(CcTask task, CcInteraction interaction, List<Map<String, Object>> created, Long nextRetryAt) {}

    // ---------------- Outbound attempt on a task ----------------

    public AttemptResult attempt(String taskId, AttemptInput in) {
        User me = CcAccess.caller();
        if (in == null) throw new FieldValidationException("disposition", "Choose what happened on the call.");
        CcSettings s = core.settings(me.getCompanyId());
        CcTask task = tasks.get(me, taskId);
        long now = System.currentTimeMillis();
        checkTaskFree(task, me, now, s);
        CcCall call = calls.check(me, in.callId());
        Map<String, String> p = CcRules.dispositionProblems(task.getKind().name(), in.disposition(), in.fields(), in.complaintCategory(),
                task.getParcelId() != null, task.getTicketId() != null, in.startedAt(), in.endedAt(), now, s);
        if (!p.isEmpty()) throw new FieldValidationException(p);
        return core.inTransaction(() -> {
            CcTask cur = mongo.findById(taskId, CcTask.class);
            checkTaskFree(cur, me, System.currentTimeMillis(), s);
            Ctx ctx = new Ctx(me, s, cur, call, in.disposition(), in.fields(), in.complaintCategory(),
                    cur.getParcelId(), cur.getTicketId(), phoneFor(cur, in.phoneUsed()), cur.getCustomerName(), cur.getOfficeId(), Direction.OUTBOUND);
            CcInteraction i = saveInteraction(ctx, in.startedAt(), in.endedAt(), in.notes());
            Decision d = decide(ctx);
            CcTask updated = updateTask(ctx, d, i);
            List<Map<String, Object>> created = new ArrayList<>(d.notes);
            created.addAll(applyEffects(ctx, i, d));
            finish(ctx, i);
            return new AttemptResult(updated, i, created, d.nextRetryAt);
        });
    }

    private static void checkTaskFree(CcTask t, User me, long now, CcSettings s) {
        if (t.getStatus() != TaskStatus.OPEN) throw CcAccess.conflict("This task is already finished.");
        if (CcRules.claimValid(t, now, s) && !Objects.equals(t.getClaimedById(), me.getUserId()))
            throw CcAccess.conflict(t.getClaimedByName() + " is working on this.");
    }

    private static String phoneFor(CcTask t, String used) {
        if (!CcRules.blank(used)) {
            String u = CcRules.normPhone(used);
            if (u.equals(t.getPhone()) || u.equals(CcRules.normPhone(t.getAltPhone()))) return u;
        }
        return t.getPhone();
    }

    // ---------------- Inbound call without a task ----------------

    public AttemptResult inbound(InboundInput in) {
        User me = CcAccess.caller();
        if (in == null) throw new FieldValidationException("disposition", "Choose what happened on the call.");
        CcSettings s = core.settings(me.getCompanyId());
        long now = System.currentTimeMillis();
        CcCall call = calls.check(me, in.callId());
        String phone = !CcRules.blank(in.phone()) ? in.phone() : call == null ? null : call.getCustomerPhone();
        if (!CcRules.validGhanaPhone(phone) && !(phone != null && phone.startsWith("+")))
            throw new FieldValidationException("phone", "Enter the caller's phone number.");
        String parcelId = !CcRules.blank(in.parcelId()) ? in.parcelId() : null;
        Parcel parcel = parcelId == null ? null : core.parcel(parcelId);
        if (parcelId != null && (parcel == null || !Objects.equals(parcel.getCompanyId(), me.getCompanyId())))
            throw new FieldValidationException("parcelId", "Parcel not found.");
        String ticketId = !CcRules.blank(in.ticketId()) ? in.ticketId() : null;
        if (ticketId != null) tickets.get(me, ticketId);
        Map<String, String> p = CcRules.dispositionProblems(CcRules.INBOUND, in.disposition(), in.fields(), in.complaintCategory(),
                parcelId != null, ticketId != null, in.startedAt(), in.endedAt(), now, s);
        if (!p.isEmpty()) throw new FieldValidationException(p);
        String office = parcel != null ? parcel.getOfficeId() : call != null ? call.getOfficeId() : CcAccess.officeOf(me);
        String name = !CcRules.blank(in.customerName()) ? in.customerName() : call != null ? call.getCustomerName() : null;
        return core.inTransaction(() -> {
            Ctx ctx = new Ctx(me, s, null, call, in.disposition(), in.fields(), in.complaintCategory(), parcelId, ticketId,
                    CcRules.normPhone(phone), name, office, Direction.INBOUND);
            CcInteraction i = saveInteraction(ctx, in.startedAt(), in.endedAt(), in.notes());
            Decision d = decide(ctx);
            List<Map<String, Object>> created = new ArrayList<>(d.notes);
            created.addAll(applyEffects(ctx, i, d));
            finish(ctx, i);
            return new AttemptResult(null, i, created, null);
        });
    }

    // ---------------- Steps ----------------

    /** Everything an outcome needs to know. */
    private record Ctx(User me, CcSettings s, CcTask task, CcCall call, String disposition, Map<String, Object> fields,
                       String complaintCategory, String parcelId, String ticketId, String phone, String customerName,
                       String officeId, Direction direction) {
        boolean reached() { return CcRules.reached(disposition); }
        Object field(String k) { return fields == null ? null : fields.get(k); }
        String companyId() { return me.getCompanyId(); }
    }

    private CcInteraction saveInteraction(Ctx c, Long startedAt, Long endedAt, String notes) {
        long now = System.currentTimeMillis();
        long start, end;
        Boolean answered = null;
        Integer talk = null;
        if (c.call() != null) {
            long[] t = CcRules.callTimes(c.call());
            start = t[0];
            end = t[1];
            answered = c.call().getAnsweredAt() != null;
            talk = c.call().getTalkSeconds();
        } else {
            start = startedAt == null ? now : startedAt;
            end = endedAt == null ? now : endedAt;
        }
        CcInteraction i = CcInteraction.builder().companyId(c.companyId()).direction(c.direction()).channel(Channel.CALL)
                .taskId(c.task() == null ? null : c.task().getId()).taskKind(c.task() == null ? null : c.task().getKind().name())
                .ticketId(c.ticketId()).parcelId(c.parcelId()).phone(c.phone()).customerName(c.customerName()).officeId(c.officeId())
                .agentId(c.me().getUserId()).agentName(c.me().getName()).startedAt(start).endedAt(end)
                .disposition(c.disposition()).fields(c.fields()).notes(CcRules.blank(notes) ? null : notes.trim()).reached(c.reached())
                .callId(c.call() == null ? null : c.call().getId()).answered(answered).talkSeconds(talk)
                .recordingAvailable(c.call() != null && c.call().isRecordingAvailable())
                .recordingConsent(c.call() == null ? null : c.call().getRecordingConsent())
                .outcomeMismatch(CcRules.outcomeMismatch(answered, talk, c.disposition()))
                .build();
        return mongo.insert(i);
    }

    /** What happens to the task (pure decisions first, side effects after). */
    private static final class Decision {
        boolean keepOpen;
        boolean countAttempt = true;
        Long notBefore;
        Long nextRetryAt;
        boolean swapPhone;
        boolean retriesRanOut;
        final List<Map<String, Object>> notes = new ArrayList<>();
    }

    private Decision decide(Ctx c) {
        Decision d = new Decision();
        CcTask t = c.task();
        if (t == null) return d;
        String disp = c.disposition();
        long now = System.currentTimeMillis();
        if (disp.equals("WRONG_NUMBER") && !CcRules.blank(t.getAltPhone()) && !Objects.equals(CcRules.normPhone(t.getAltPhone()), c.phone())) {
            d.keepOpen = true;
            d.countAttempt = false;
            d.swapPhone = true;
            d.notes.add(CcTicketService.line("TASK", t.getId(), "Switched to the alternative number " + CcRules.normPhone(t.getAltPhone())));
        } else if (CcRules.UNREACHED_RETRY.contains(disp)) {
            int attempts = t.getAttempts() + 1;
            Long next = CcRules.nextRetry(attempts, now, c.s());
            if (next != null) {
                d.keepOpen = true;
                d.notBefore = next;
                d.nextRetryAt = next;
                d.notes.add(CcTicketService.line("TASK", t.getId(), "Retry at " + CcRules.hhmm(next) + (CcRules.ymd(next).equals(CcRules.ymd(now)) ? "" : " on " + CcRules.ymd(next))));
            } else {
                d.retriesRanOut = true;
            }
        } else if (disp.equals("COMPLAINT") && CcRules.DELIVERY_WORK.contains(t.getKind())) {
            d.keepOpen = true;
        }
        return d;
    }

    private CcTask updateTask(Ctx c, Decision d, CcInteraction i) {
        CcTask t = c.task();
        long now = System.currentTimeMillis();
        Update u = new Update().set("lastAttemptAt", now).set("lastDisposition", c.disposition())
                .unset("claimedById").unset("claimedByName").unset("claimedAt");
        if (d.countAttempt) u.inc("attempts", 1);
        if (d.swapPhone) u.set("phone", CcRules.normPhone(t.getAltPhone())).set("altPhone", t.getPhone());
        if (d.notBefore != null) u.set("notBefore", d.notBefore);
        if (!d.keepOpen) u.set("status", TaskStatus.DONE).set("doneAt", now).set("doneByName", c.me().getName());
        return mongo.findAndModify(new Query(Criteria.where("_id").is(t.getId())), u, FindAndModifyOptions.options().returnNew(true), CcTask.class);
    }

    private List<Map<String, Object>> applyEffects(Ctx c, CcInteraction i, Decision d) {
        List<Map<String, Object>> created = new ArrayList<>();
        String disp = c.disposition();
        String companyId = c.companyId();
        Parcel parcel = c.parcelId() == null ? null : core.parcel(c.parcelId());
        String date = dateField(c, "date");
        Map<String, String> v = core.values(parcel, c.officeId(), c.customerName());
        String byName = c.me().getName();
        long now = System.currentTimeMillis();

        switch (disp) {
            case "CONFIRMED_HOME" -> {
                updateParcel(c.parcelId(), new Update().set("hasCalled", true).set("homeDelivery", true).set("scheduledDeliveryDate", date));
                created.add(CcTicketService.line("PARCEL", c.parcelId(), "Home delivery on " + date));
                v.put("date", date);
                sms(created, c, "tpl-confirm", v);
            }
            case "CHOSE_PICKUP" -> {
                updateParcel(c.parcelId(), new Update().set("hasCalled", true).set("homeDelivery", false).set("deliveryCost", 0d));
                created.add(CcTicketService.line("PARCEL", c.parcelId(), "Changed to station pickup, no delivery fee"));
                sms(created, c, "tpl-pickup", v);
            }
            case "RESCHEDULED" -> {
                updateParcel(c.parcelId(), new Update().set("hasCalled", true).set("scheduledDeliveryDate", date));
                created.add(CcTicketService.line("PARCEL", c.parcelId(), "New delivery date " + date));
                v.put("date", date);
                sms(created, c, "tpl-confirm", v);
            }
            case "ADDRESS_UPDATED" -> {
                String address = CcRules.str(c.field("address")).trim();
                String landmark = CcRules.str(c.field("landmark"));
                if (!CcRules.blank(landmark)) address = address + " (near " + landmark.trim() + ")";
                Update u = new Update().set("hasCalled", true).set("receiverAddress", address);
                if (date != null) u.set("scheduledDeliveryDate", date);
                updateParcel(c.parcelId(), u);
                created.add(CcTicketService.line("PARCEL", c.parcelId(), "Address updated"));
                if (parcel != null && parcel.getReceiverLatitude() == null) sms(created, c, "tpl-location", v);
            }
            case "LOCATION_LINK_SENT" -> {
                sms(created, c, "tpl-location", v);
                if (parcel != null && parcel.getReceiverLatitude() == null) {
                    long at = now + 4 * CcRules.HOUR;
                    CcTask t = tasks.add(CcTask.builder().companyId(companyId).kind(TaskKind.ADDRESS_FIX).parcelId(c.parcelId())
                            .customerName(c.customerName()).phone(c.phone()).altPhone(parcel.getAlternativePhoneNumber() == null ? null : CcRules.normPhone(parcel.getAlternativePhoneNumber()))
                            .officeId(c.officeId()).reason("Location link sent; no pin yet").dueAt(at).notBefore(at)
                            .codAmount(CcTaskService.codOf(parcel)).sourceKey("ADDRESS_FIX:" + c.parcelId() + ":link:" + i.getId()).build());
                    created.add(CcTicketService.line("TASK", t.getId(), "Back in the queue at " + CcRules.hhmm(at) + " if no pin arrives"));
                }
            }
            case "CALLBACK_REQUESTED" -> {
                long at = CcRules.toLong(c.field("callbackAt"));
                CcTask t = tasks.add(CcTask.builder().companyId(companyId).kind(TaskKind.CALLBACK).parcelId(c.parcelId()).ticketId(c.ticketId())
                        .customerName(c.customerName()).phone(c.phone()).altPhone(c.task() == null ? null : c.task().getAltPhone())
                        .officeId(c.officeId()).reason("Asked to be called back" + (c.task() == null ? "" : " (" + CcRules.kindLabel(c.task().getKind()).toLowerCase() + ")"))
                        .dueAt(at).notBefore(at - 5 * CcRules.MIN).ticketPriority(c.task() == null ? null : c.task().getTicketPriority())
                        .codAmount(parcel == null ? null : CcTaskService.codOf(parcel)).build());
                created.add(CcTicketService.line("TASK", t.getId(), "Callback at " + CcRules.hhmm(at) + " on " + CcRules.ymd(at)));
            }
            case "WILL_COLLECT" -> {
                LocalDate by = CcRules.parseDate(c.field("collectBy"));
                LocalDate after = by.plusDays(1);
                long at = CcRules.epochOf(after, LocalTime.parse(c.s().getCallingHours().getStart()));
                CcTask t = tasks.add(CcTask.builder().companyId(companyId).kind(TaskKind.STORAGE_REMINDER).parcelId(c.parcelId())
                        .customerName(c.customerName()).phone(c.phone()).officeId(c.officeId())
                        .reason("Said they'd collect by " + by).dueAt(at).notBefore(at)
                        .sourceKey("STORAGE_REMINDER:" + c.parcelId() + ":collectBy:" + by).build());
                created.add(CcTicketService.line("TASK", t.getId(), "Reminder on " + after + " if not collected"));
            }
            case "REFUSED" -> {
                // The parcel shows on the station's Returns page to decide on (RETURNS_BACKEND_SPEC 2.2, stage 3).
                if (c.parcelId() != null) {
                    mongo.updateFirst(new Query(Criteria.where("_id").is(c.parcelId())),
                            new Update().set("refusedAt", System.currentTimeMillis())
                                    .set("refusalDetail", CcRules.blank(i.getNotes()) ? "Refused the parcel" : i.getNotes().trim()),
                            Parcel.class);
                }
                CcTicketService.Opened o = tickets.open(c.me(), new CcTicketService.NewTicket("RETURN", null,
                        "Customer refused the parcel. Start the return to the sender." + noteSuffix(i), c.parcelId(), c.customerName(), c.phone(),
                        channel(c).name(), c.officeId()), null);
                created.add(CcTicketService.line("TICKET", o.ticket().getId(), "Return ticket " + o.ticket().getRef() + " sent to the station"));
            }
            case "WRONG_NUMBER" -> {
                if (!d.swapPhone) {
                    CcTicketService.Opened o = tickets.open(c.me(), new CcTicketService.NewTicket("WRONG_ADDRESS", null,
                            "Wrong number for the receiver (" + c.phone() + "). Get the right number from the sender.", c.parcelId(), c.customerName(),
                            c.phone(), TicketChannel.STATION.name(), c.officeId()), null);
                    created.add(CcTicketService.line("TICKET", o.ticket().getId(), "Ticket " + o.ticket().getRef() + ": the station will get the right number"));
                }
            }
            case "NO_ANSWER", "BUSY", "SWITCHED_OFF" -> {
                CcTask t = c.task();
                if (t != null && t.getAttempts() == 0 && c.s().isSmsOnFirstMiss() && !disp.equals("BUSY"))
                    sms(created, c, "tpl-missed", v);
                if (d.retriesRanOut) {
                    if (c.parcelId() != null) {
                        updateParcel(c.parcelId(), new Update().set("callOutCome", CallCenterCallOutCome.UNREACHABLE)
                                .set("callCenterRemark", "Unreachable after " + (t.getAttempts() + 1) + " calls. Hold home delivery until the customer is reached."));
                        created.add(CcTicketService.line("PARCEL", c.parcelId(), "Flagged unreachable; home delivery on hold"));
                    }
                    core.tellStaff(core.supervisorsToTell(companyId, c.officeId()), "Contact centre couldn't reach " + nz(c.customerName(), "the customer")
                            + (c.parcelId() == null ? "" : " about parcel " + c.parcelId()) + " after " + (t.getAttempts() + 1) + " calls.");
                    created.add(CcTicketService.line("TASK", t.getId(), "Retries used up; the station has been told"));
                }
            }
            case "NOT_RECEIVED" -> {
                CcTicketService.Opened o = tickets.open(c.me(), new CcTicketService.NewTicket("NOT_RECEIVED", "URGENT",
                        "Customer says they didn't receive the parcel." + noteSuffix(i), c.parcelId(), c.customerName(), c.phone(),
                        channel(c).name(), c.officeId()), null);
                escalateToStation(o.ticket(), byName, "Customer says the parcel wasn't received.");
                created.addAll(o.created());
                created.add(CcTicketService.line("TICKET", o.ticket().getId(), "Urgent ticket " + o.ticket().getRef() + " sent to the station"));
            }
            case "COMPLAINT" -> {
                String summary = CcRules.blank(i.getNotes()) ? "Complaint raised on a call." : i.getNotes();
                if (summary.length() < 10) summary = "Complaint: " + summary;
                CcTicketService.Opened o = tickets.open(c.me(), new CcTicketService.NewTicket(c.complaintCategory(), null, summary,
                        c.parcelId(), c.customerName(), c.phone(), channel(c).name(), c.officeId()), null);
                created.addAll(o.created());
            }
            case "TICKET_UPDATE", "TICKET_RESOLVED" -> {
                CcTicket t = mongo.findById(c.ticketId(), CcTicket.class);
                if (t != null) {
                    t.getNotes().add(CcTicketService.note(now, byName, "Spoke to the customer: " + nz(i.getNotes(), disp.equals("TICKET_RESOLVED") ? "Told them it's resolved." : "Gave an update."), false));
                    if (t.getFirstResponseAt() == null) t.setFirstResponseAt(now);
                    if (t.getStatus() == TicketStatus.WAITING_CUSTOMER) t.setStatus(TicketStatus.OPEN);
                    t.setUpdatedAt(now);
                    mongo.save(t);
                    created.add(CcTicketService.line("TICKET", t.getId(), "Note added to " + t.getRef()
                            + (disp.equals("TICKET_RESOLVED") ? ". Record the resolution on the ticket." : "")));
                }
            }
            default -> { }
        }

        // Reached on a parcel: the classic call-centre flags, so the old screens agree.
        if (c.reached() && c.parcelId() != null && !"NOT_RECEIVED".equals(disp)) {
            updateParcel(c.parcelId(), new Update().set("hasCallCenterSpokenToClient", true).set("callOutCome", CallCenterCallOutCome.REACHED));
        }
        // Tickets: a reached outcome on a task linked to a ticket is its first response.
        if (c.reached() && c.ticketId() != null) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(c.ticketId()).and("firstResponseAt").is(null)),
                    new Update().set("firstResponseAt", now).set("updatedAt", now), CcTicket.class);
            tasks.closeForTicket(companyId, c.ticketId(), c.task() == null ? null : c.task().getId(), byName);
        }
        // Close related work.
        String except = c.task() == null ? null : c.task().getId();
        if (CcRules.REACHED_DELIVERY.contains(disp)) {
            long n = tasks.closeForParcel(companyId, c.parcelId(), List.copyOf(CcRules.DELIVERY_WORK), except, byName);
            if (n > 0) created.add(CcTicketService.line("TASK", null, "Closed " + n + " other call" + (n == 1 ? "" : "s") + " about this parcel"));
        }
        if (disp.equals("CONFIRMED_RECEIVED") || disp.equals("NOT_RECEIVED")) tasks.closeForParcel(companyId, c.parcelId(), List.of(TaskKind.FOLLOW_UP), except, byName);
        // A missed incoming call's callback closes once we get through to the number.
        if (c.reached() && c.phone() != null) {
            Criteria cb = Criteria.where("companyId").is(companyId).and("kind").is(TaskKind.CALLBACK).and("phone").is(c.phone()).and("callId").ne(null);
            if (except != null) cb = cb.and("_id").ne(except);
            tasks.close(cb, byName);
        }
        return created;
    }

    private void finish(Ctx c, CcInteraction i) {
        calls.attach(c.call(), i.getId());
        tasks.freeAgent(c.me().getUserId(), null, c.me().getName());
    }

    // ---------------- Helpers ----------------

    private void sms(List<Map<String, Object>> created, Ctx c, String template, Map<String, String> v) {
        CcCore.Sent s = core.sendSystem(c.companyId(), template, c.phone(), v, c.parcelId(), c.ticketId(),
                c.task() == null ? null : c.task().getId(), c.officeId(), c.customerName());
        if (s != null) created.add(CcTicketService.line("SMS", s.interactionId(), s.text()));
    }

    private void updateParcel(String parcelId, Update u) {
        if (parcelId == null) return;
        mongo.updateFirst(new Query(Criteria.where("_id").is(parcelId)), u.set("updatedAt", System.currentTimeMillis()), Parcel.class);
    }

    private void escalateToStation(CcTicket t, String byName, String reason) {
        long now = System.currentTimeMillis();
        t.setEscalatedTo(EscalatedTo.STATION);
        t.setEscalationReason(reason);
        t.setStatus(TicketStatus.WAITING_STATION);
        t.getNotes().add(CcTicketService.note(now, byName, "Escalated to the station: " + reason, true));
        mongo.save(t);
        core.tellStaff(core.supervisorsToTell(t.getCompanyId(), t.getOfficeId()), "Urgent: " + t.getRef() + " — " + reason
                + (t.getParcelId() == null ? "" : " Parcel " + t.getParcelId() + "."));
    }

    private static TicketChannel channel(Ctx c) {
        return c.direction() == Direction.INBOUND ? TicketChannel.INBOUND_CALL : TicketChannel.CALL;
    }

    private static String dateField(Ctx c, String key) {
        LocalDate d = CcRules.parseDate(c.field(key));
        return d == null ? null : d.toString();
    }

    private static String noteSuffix(CcInteraction i) {
        return CcRules.blank(i.getNotes()) ? "" : " " + i.getNotes();
    }

    private static String nz(String s, String fallback) {
        return CcRules.blank(s) ? fallback : s;
    }

}
