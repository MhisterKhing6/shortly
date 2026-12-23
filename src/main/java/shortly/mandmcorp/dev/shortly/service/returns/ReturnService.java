package shortly.mandmcorp.dev.shortly.service.returns;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.CounterPaymentMethod;
import shortly.mandmcorp.dev.shortly.enums.ParcelStatus;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.CounterCharge;
import shortly.mandmcorp.dev.shortly.model.CounterCollection;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.returns.ParcelReturn;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.CandidateWhy;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnAction;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnRoute;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnEnums.ReturnStatus;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnSettings;
import shortly.mandmcorp.dev.shortly.model.returns.ReturnToSender;
import shortly.mandmcorp.dev.shortly.repository.OfficeRepository;
import shortly.mandmcorp.dev.shortly.service.counter.CounterService;
import shortly.mandmcorp.dev.shortly.service.driverpay.DriverFeeLineService;
import shortly.mandmcorp.dev.shortly.service.notification.sms.BulkSmsService;
import shortly.mandmcorp.dev.shortly.utils.CounterPickupRules;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

/**
 * Return parcels to their sender (RETURNS_BACKEND_SPEC, stages 1 and 2). Front desk and managers only, and the
 * station always comes from the caller's account. Each step moves the return with a conditional update on its
 * status, so two clicks give one change and one 409; the parcel's returnToSender changes in the same
 * transaction. The sender's text goes out after the step is saved and never undoes it.
 */
@Service
@Slf4j
public class ReturnService {

    static final long CLOSED_LIST_DAYS = 90;

    private final MongoTemplate mongo;
    private final TransactionTemplate tx;
    private final OfficeRepository offices;
    private final CounterService counter;
    private final DriverFeeLineService feeLines;
    private final BulkSmsService sms;
    private final ApplicationEventPublisher events;

    public ReturnService(MongoTemplate mongo, TransactionTemplate tx, OfficeRepository offices, CounterService counter,
                         DriverFeeLineService feeLines, BulkSmsService sms, ApplicationEventPublisher events) {
        this.mongo = mongo;
        this.tx = tx;
        this.offices = offices;
        this.counter = counter;
        this.feeLines = feeLines;
        this.sms = sms;
        this.events = events;
    }

    /** Published after a return is saved, so the contact centre can close the parcel's open calls (stage 3). */
    public record ReturnStarted(String companyId, String parcelId, String returnId) {}

    // ------------------------------------------------------------------ requests and answers

    public record Candidate(String parcelId, String senderName, String senderPhoneNumber, String receiverName,
                            String recieverPhoneNumber, String parcelDescription, String shelfName, boolean homeDelivery,
                            CandidateWhy why, String detail, Long since) {}

    public record SendBody(String driverName, String driverPhoneNumber, String vehicleNumber) {}

    public record HandOverBody(String collectedByName, String collectedByPhone, Double amountPaid, CounterPaymentMethod paymentMethod,
                               String momoReference, String varianceReason, String varianceNote, Double amountDue,
                               Double varianceAmount) {}

    public record CancelBody(String reason) {}

    public record SettingsBody(Double returnFee) {}

    public record SettingsView(double returnFee, Long updatedAt, String updatedByName) {}

    /** The caller: front desk or manager, at a station. */
    record Caller(User user, String companyId, String officeId, boolean manager) {
        String name() { return user.getName(); }
    }

    // ------------------------------------------------------------------ candidates

    /** Parcels at the caller's station that a rider brought back or the recipient refused, oldest first. */
    public List<Candidate> candidates() {
        Caller c = caller();
        Criteria waiting = new Criteria().orOperator(
                Criteria.where("returned").is(true),
                new Criteria().andOperator(Criteria.where("returned").exists(false), Criteria.where("returnCount").gt(0)),
                Criteria.where("refusedAt").ne(null));
        Query q = new Query(new Criteria().andOperator(
                Criteria.where("companyId").is(c.companyId()),
                Criteria.where("officeId").is(c.officeId()),
                Criteria.where("isDelivered").is(false),
                Criteria.where("parcelStatus").ne(ParcelStatus.REVERSED.name()),
                waiting)).limit(1000);
        List<Candidate> out = new ArrayList<>();
        for (Parcel p : mongo.find(q, Parcel.class)) {
            CandidateWhy why = ReturnRules.why(p);
            if (why == null || ReturnRules.startBlocker(p) != null) continue;
            out.add(candidate(p, why));
        }
        out.sort(Comparator.comparing(Candidate::since, Comparator.nullsFirst(Comparator.naturalOrder())));
        return out;
    }

    private static Candidate candidate(Parcel p, CandidateWhy why) {
        boolean refused = why == CandidateWhy.REFUSED;
        Long since = refused ? p.getRefusedAt() : (p.getReturnedAt() != null ? p.getReturnedAt() : p.getUpdatedAt());
        String detail = refused ? p.getRefusalDetail() : p.getReturnedReason();
        return new Candidate(p.getParcelId(), p.getSenderName(), p.getSenderPhoneNumber(), p.getReceiverName(),
                p.getRecieverPhoneNumber(), p.getParcelDescription(), p.getShelfName(), p.isHomeDelivery(), why, detail, since);
    }

    /** The recipient still wants it: clear the returned flag and any refusal. The rider's record isn't touched. */
    public Parcel deliverAgain(String parcelId) {
        Caller c = caller();
        Parcel p = parcelAtStation(c, parcelId);
        String blocker = ReturnRules.startBlocker(p);
        if (blocker != null) throw conflict(blocker);
        if (ReturnRules.why(p) == null) throw conflict("There is nothing to clear on this parcel: it isn't waiting for a decision.");
        long n = mongo.updateFirst(new Query(new Criteria().andOperator(Criteria.where("_id").is(parcelId), notGoingBack())),
                new Update().set("returned", false).unset("refusedAt").unset("refusalDetail"), Parcel.class).getModifiedCount();
        if (n == 0) throw conflict("This parcel has just changed. Refresh and try again.");
        return mongo.findById(parcelId, Parcel.class);
    }

    // ------------------------------------------------------------------ returns

    /** Returns that start at or go to the caller's station, newest first: every open one, and closed ones of the last 90 days. */
    public List<ParcelReturn> list() {
        Caller c = caller();
        long since = System.currentTimeMillis() - CLOSED_LIST_DAYS * 24 * 60 * 60 * 1000L;
        Query q = new Query(new Criteria().andOperator(
                Criteria.where("companyId").is(c.companyId()),
                new Criteria().orOperator(Criteria.where("fromOfficeId").is(c.officeId()), Criteria.where("toOfficeId").is(c.officeId())),
                new Criteria().orOperator(Criteria.where("closedAt").is(null), Criteria.where("closedAt").gte(since))))
                .with(Sort.by(Sort.Direction.DESC, "startedAt")).limit(2000);
        return mongo.find(q, ParcelReturn.class);
    }

    public ParcelReturn get(String id) {
        return visible(caller(), id);
    }

    public ParcelReturn start(ReturnRules.StartInput in) {
        Caller c = caller();
        Map<String, String> problems = ReturnRules.startProblems(in, c.officeId());
        if (!problems.isEmpty()) throw new FieldValidationException(problems);

        double stationFee = settingsOf(c).getReturnFee();
        double fee = stationFee;
        if (in.returnFee() != null) {
            double sent = CounterPickupRules.round2(in.returnFee());
            if (!c.manager() && Math.abs(sent - stationFee) > 0.001) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a manager can change the return fee.");
            }
            fee = sent;
        }

        Parcel p = parcelAtStation(c, in.parcelId());
        String blocker = ReturnRules.startBlocker(p);
        if (blocker != null) throw conflict(blocker);

        ReturnRoute route = ReturnRules.route(in.route());
        Office to = null;
        if (route == ReturnRoute.STATION) {
            to = offices.findById(in.toOfficeId()).filter(o -> Objects.equals(o.getCompanyId(), c.companyId())).orElse(null);
            if (to == null) throw new FieldValidationException("toOfficeId", "Choose a station of your company.");
        }
        long now = System.currentTimeMillis();
        ReturnStatus status = ReturnRules.initialStatus(route);
        String senderName = in.senderName().trim();
        String senderPhone = in.senderPhoneNumber().trim();
        ParcelReturn r = ParcelReturn.builder()
                .companyId(c.companyId()).parcelId(p.getParcelId()).openParcelId(p.getParcelId())
                .status(status).route(route).reason(in.reason().trim())
                .note(ReturnRules.blank(in.note()) ? null : in.note().trim())
                .fromOfficeId(c.officeId()).fromOfficeName(officeName(c.officeId()))
                .toOfficeId(to == null ? null : to.getId()).toOfficeName(to == null ? null : to.getName())
                .senderName(senderName).senderPhoneNumber(senderPhone)
                .receiverName(p.getReceiverName()).parcelDescription(p.getParcelDescription())
                .startedAt(now).startedByName(c.name())
                .returnFee(fee)
                .history(new ArrayList<>(List.of(new ParcelReturn.HistoryEntry(now, ReturnAction.START, c.name()))))
                .build();

        ParcelReturn saved = inTx(() -> {
            ParcelReturn ins;
            try {
                ins = mongo.insert(r);
            } catch (DuplicateKeyException e) {
                throw conflict("This parcel is already going back to the sender.");
            }
            // Claim the parcel only while it's still free: not going back, not with a rider, not delivered or collected.
            long claimed = mongo.updateFirst(new Query(new Criteria().andOperator(
                            Criteria.where("_id").is(p.getParcelId()), notGoingBack(), noRider(),
                            Criteria.where("isDelivered").is(false), Criteria.where("counterPayment").is(null))),
                    new Update().set("returnToSender", new ReturnToSender(ins.getId(), status))
                            .set("senderName", senderName).set("senderPhoneNumber", senderPhone),
                    Parcel.class).getModifiedCount();
            if (claimed == 0) {
                Parcel now2 = mongo.findById(p.getParcelId(), Parcel.class);
                String b = now2 == null ? null : ReturnRules.startBlocker(now2);
                throw conflict(b != null ? b : "This parcel has just changed. Refresh and try again.");
            }
            return ins;
        });

        events.publishEvent(new ReturnStarted(c.companyId(), saved.getParcelId(), saved.getId()));
        if (status == ReturnStatus.READY_FOR_SENDER) textSender(saved);
        return mongo.findById(saved.getId(), ParcelReturn.class);
    }

    public ParcelReturn send(String id, SendBody body) {
        Caller c = caller();
        ParcelReturn r = visible(c, id);
        requireStep(r, ReturnAction.SEND, c);
        Map<String, String> problems = body == null ? ReturnRules.sendProblems(null, null, null)
                : ReturnRules.sendProblems(body.driverName(), body.driverPhoneNumber(), body.vehicleNumber());
        if (!problems.isEmpty()) throw new FieldValidationException(problems);
        long now = System.currentTimeMillis();
        return move(r, ReturnAction.SEND, c, now, new Update().set("sentAt", now)
                .set("driverName", body.driverName().trim()).set("driverPhoneNumber", body.driverPhoneNumber().trim())
                .set("vehicleNumber", body.vehicleNumber().trim()));
    }

    public ParcelReturn arrive(String id) {
        Caller c = caller();
        ParcelReturn r = visible(c, id);
        requireStep(r, ReturnAction.ARRIVE, c);
        long now = System.currentTimeMillis();
        ParcelReturn moved = move(r, ReturnAction.ARRIVE, c, now, new Update().set("arrivedAt", now));
        textSender(moved);
        return mongo.findById(id, ParcelReturn.class);
    }

    public ParcelReturn handOver(String id, HandOverBody body) {
        Caller c = caller();
        ParcelReturn r = visible(c, id);
        requireStep(r, ReturnAction.HAND_OVER, c);
        Map<String, String> problems = new LinkedHashMap<>();
        if (body == null || ReturnRules.blank(body.collectedByName())) problems.put("collectedByName", "Enter who collected it.");
        if (body == null || ReturnRules.blank(body.collectedByPhone())) problems.put("collectedByPhone", "Enter their phone number.");
        double fee = r.getReturnFee();
        if (fee > 0 && (body == null || body.amountPaid() == null)) problems.put("amountPaid", "Enter the amount paid.");
        if (!problems.isEmpty()) throw new FieldValidationException(problems);

        // The amount due comes from the return, never from the request.
        double paid = 0, variance = 0;
        if (fee > 0) {
            paid = CounterPickupRules.round2(body.amountPaid());
            variance = CounterPickupRules.validatePayment(fee, body.amountDue(), paid, body.varianceAmount(), body.paymentMethod(),
                    body.momoReference(), body.varianceReason(), body.varianceNote());
        }
        long now = System.currentTimeMillis();
        final double feePaid = paid, feeVariance = variance;
        Update update = new Update().set("closedAt", now).unset("openParcelId")
                .set("collectedByName", body.collectedByName().trim()).set("collectedByPhone", body.collectedByPhone().trim());
        if (fee > 0) update.set("feePaid", feePaid);
        return inTx(() -> {
            ParcelReturn moved = move(r, ReturnAction.HAND_OVER, c, now, update);
            if (fee > 0) {
                CounterCollection row = feeRow(moved, c, body, feePaid, feeVariance, now);
                try {
                    row = mongo.insert(row);
                } catch (DuplicateKeyException e) {
                    throw conflict("A payment is already recorded for this parcel at the counter.");
                }
                mongo.updateFirst(new Query(Criteria.where("_id").is(id)), new Update().set("counterCollectionId", row.getId()), ParcelReturn.class);
            }
            feeLines.markReturnedToSender(r.getParcelId(), now);
            return mongo.findById(id, ParcelReturn.class);
        });
    }

    public ParcelReturn cancel(String id, CancelBody body) {
        Caller c = caller();
        ParcelReturn r = visible(c, id);
        requireStep(r, ReturnAction.CANCEL, c);
        if (body == null || ReturnRules.blank(body.reason())) throw new FieldValidationException("reason", "Say why the return is cancelled.");
        long now = System.currentTimeMillis();
        return inTx(() -> {
            move(r, ReturnAction.CANCEL, c, now, new Update().set("closedAt", now).unset("openParcelId").set("cancelReason", body.reason().trim()));
            return mongo.findById(id, ParcelReturn.class);
        });
    }

    // ------------------------------------------------------------------ settings

    public SettingsView settings() {
        ReturnSettings s = settingsOf(caller());
        return new SettingsView(s.getReturnFee(), s.getUpdatedAt(), s.getUpdatedByName());
    }

    public SettingsView saveSettings(SettingsBody body) {
        Caller c = caller();
        if (!c.manager()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a manager can change the return fee.");
        Double fee = body == null ? null : body.returnFee();
        if (fee == null) throw new FieldValidationException("returnFee", "Enter the return fee (0 for free).");
        String problem = ReturnRules.feeProblem(fee);
        if (problem != null) throw new FieldValidationException("returnFee", problem);
        ReturnSettings s = ReturnSettings.builder().officeId(c.officeId()).companyId(c.companyId())
                .returnFee(CounterPickupRules.round2(fee)).updatedAt(System.currentTimeMillis()).updatedByName(c.name()).build();
        mongo.save(s);
        return new SettingsView(s.getReturnFee(), s.getUpdatedAt(), s.getUpdatedByName());
    }

    // ------------------------------------------------------------------ helpers

    Caller caller() {
        User u = CurrentUser.get();
        if (u.getRole() != UserRole.FRONTDESK && u.getRole() != UserRole.MANAGER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only front desk and station managers can work on returns.");
        }
        String office = CurrentUser.officeId(u);
        if (office == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your account isn't linked to a station.");
        return new Caller(u, u.getCompanyId(), office, u.getRole() == UserRole.MANAGER);
    }

    private ReturnSettings settingsOf(Caller c) {
        ReturnSettings s = mongo.findById(c.officeId(), ReturnSettings.class);
        if (s == null || !Objects.equals(s.getCompanyId(), c.companyId())) {
            return ReturnSettings.builder().officeId(c.officeId()).companyId(c.companyId()).returnFee(0).build();
        }
        return s;
    }

    private Parcel parcelAtStation(Caller c, String parcelId) {
        Parcel p = parcelId == null ? null : mongo.findById(parcelId, Parcel.class);
        if (p == null || !Objects.equals(p.getCompanyId(), c.companyId()) || !Objects.equals(p.getOfficeId(), c.officeId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Parcel not found at your station.");
        }
        return p;
    }

    /** A return of the caller's company that starts at or goes to their station (404 otherwise). */
    private ParcelReturn visible(Caller c, String id) {
        ParcelReturn r = id == null ? null : mongo.findById(id, ParcelReturn.class);
        if (r == null || !Objects.equals(r.getCompanyId(), c.companyId())
                || !(Objects.equals(r.getFromOfficeId(), c.officeId()) || Objects.equals(r.getToOfficeId(), c.officeId()))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Return not found.");
        }
        return r;
    }

    private static void requireStep(ParcelReturn r, ReturnAction action, Caller c) {
        if (!ReturnRules.canDo(r, action, c.officeId())) throw conflict(ReturnRules.MOVED_ON);
    }

    /**
     * Moves the return one step with a conditional update on its status, adds the history line and mirrors the
     * status on the parcel (cleared on cancel). 409 when someone else moved it first.
     */
    private ParcelReturn move(ParcelReturn r, ReturnAction action, Caller c, long now, Update extra) {
        ReturnStatus to = ReturnRules.next(r.getStatus(), r.getRoute(), action);
        if (to == null) throw conflict(ReturnRules.MOVED_ON);
        extra.set("status", to).push("history", new ParcelReturn.HistoryEntry(now, action, c.name()));
        long n = mongo.updateFirst(new Query(Criteria.where("_id").is(r.getId()).and("status").is(r.getStatus())), extra, ParcelReturn.class)
                .getModifiedCount();
        if (n == 0) throw conflict(ReturnRules.MOVED_ON);
        Query parcelOnReturn = new Query(Criteria.where("_id").is(r.getParcelId()).and("returnToSender.returnId").is(r.getId()));
        Update parcelUpdate = to == ReturnStatus.CANCELLED ? new Update().set("returnToSender", null)
                : new Update().set("returnToSender.status", to);
        mongo.updateFirst(parcelOnReturn, parcelUpdate, Parcel.class);
        return mongo.findById(r.getId(), ParcelReturn.class);
    }

    private CounterCollection feeRow(ParcelReturn r, Caller c, HandOverBody body, double paid, double variance, long now) {
        boolean noVariance = Math.abs(variance) <= 0.01;
        return CounterCollection.builder()
                .parcelId(r.getParcelId()).companyId(c.companyId()).officeId(c.officeId())
                .businessDate(counter.openBusinessDate(c.officeId()).toString())
                .pickedUpAt(now)
                .receiverName(r.getSenderName())
                .collectedByName(body.collectedByName().trim()).collectedByPhone(body.collectedByPhone().trim())
                .amountDue(r.getReturnFee()).amountPaid(paid).varianceAmount(variance)
                .paymentMethod(paid > 0 ? body.paymentMethod() : null)
                .momoReference(body.paymentMethod() == CounterPaymentMethod.MOMO ? body.momoReference() : null)
                .varianceReason(noVariance ? null : body.varianceReason())
                .varianceNote(noVariance ? null : body.varianceNote())
                .charges(new ArrayList<>(List.of(new CounterCharge("return", "Return fee", r.getReturnFee()))))
                .recordedById(c.user().getUserId()).recordedByName(c.name())
                .source("RETURN").returnId(r.getId())
                .build();
    }

    /** The "ready to collect" text (spec 8). A failed text leaves senderTextedAt null and never undoes the step. */
    private void textSender(ParcelReturn r) {
        if (r == null || r.getStatus() != ReturnStatus.READY_FOR_SENDER || r.getSenderTextedAt() != null
                || !ReturnRules.textsSender(r.getRoute())) return;
        String station = r.getRoute() == ReturnRoute.COLLECT_HERE ? r.getFromOfficeName() : r.getToOfficeName();
        String text = ReturnRules.readyText(r.getSenderName(), r.getParcelId(), station, r.getReason(), r.getReturnFee());
        try {
            if (sms.sendText(r.getSenderPhoneNumber(), text)) {
                mongo.updateFirst(new Query(Criteria.where("_id").is(r.getId()).and("senderTextedAt").is(null)),
                        new Update().set("senderTextedAt", System.currentTimeMillis()), ParcelReturn.class);
            }
        } catch (RuntimeException e) {
            log.warn("Return {}: text to the sender failed: {}", r.getId(), e.getMessage());
        }
    }

    private String officeName(String officeId) {
        return officeId == null ? null : offices.findById(officeId).map(Office::getName).orElse(null);
    }

    static Criteria notGoingBack() {
        return ReturnRules.notGoingBackCriteria();
    }

    private static Criteria noRider() {
        return new Criteria().andOperator(Criteria.where("activeAssignmentId").is(null), Criteria.where("isParcelAssigned").ne(true));
    }

    private <T> T inTx(java.util.function.Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
