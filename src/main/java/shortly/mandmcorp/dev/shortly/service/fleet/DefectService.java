package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectCategory;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectDisposition;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectSource;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.WorkOrderKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.WorkOrderStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.WorkOrder;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;

/** Part E: defects and repair work orders. */
@Service
@RequiredArgsConstructor
public class DefectService {

    private static final long REPEAT_WINDOW_MS = 60L * FleetRules.DAY_MS;

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetEventService events;
    private final FleetRefService refs;
    private final FleetSettingsService settings;
    private final FleetNotifier notifier;
    private final UserRepository userRepository;

    // =================== Defects ===================

    public List<Defect> list(String status, String vehicleId, String officeId) {
        FleetAccess.Caller c = access.caller();
        Criteria cr = FleetAccess.companyCriteria(c);
        if (c.isRider()) {
            cr.and("reportedById").is(c.id());
        } else {
            String office = access.officeFilter(c, officeId);
            if (office != null) cr.and("officeId").is(office);
        }
        if (!FleetAccess.blank(status)) cr.and("status").is(parse(DefectStatus.class, status, "status"));
        if (!FleetAccess.blank(vehicleId)) cr.and("vehicleId").is(vehicleId);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "reportedAt")).limit(500), Defect.class);
    }

    /** POST /defects by a rider (RIDER_REPORT) or a manager (MANAGER). */
    public Defect report(FleetRequests.DefectBody body) {
        FleetAccess.Caller c = access.caller();
        if (body == null || FleetAccess.blank(body.getVehicleId())) throw FleetAccess.bad("vehicleId", "Choose the vehicle.");
        if (body.getCategory() == null) throw FleetAccess.bad("category", "Choose a category.");
        if (body.getSeverity() == null) throw FleetAccess.bad("severity", "Choose how serious it is.");
        if (FleetAccess.blank(body.getDescription())) throw FleetAccess.bad("description", "Describe the problem.");
        Vehicle v = core.vehicle(c, body.getVehicleId());
        Defect d = create(v, c.isRider() ? DefectSource.RIDER_REPORT : DefectSource.MANAGER, body.getCategory(), body.getSeverity(),
                body.getDescription().trim(), body.getPhotos(), null, c.id(), c.name(), c.isRider() ? c.id() : null, c.isRider() ? c.name() : null);
        if (c.isRider() && body.getSeverity() == Severity.CRITICAL) {
            if (core.takeOffRoad(v, "Critical defect reported by rider (" + d.getRef() + ")", c.id(), c.name())) {
                notifier.smsManagers(v.getOfficeId(), "Vehicle " + v.getAssetId() + " is off the road: " + c.name()
                        + " reported a critical defect (" + FleetRules.label(body.getCategory()) + "): " + d.getDescription());
            }
        }
        return d;
    }

    /** Creates a defect (any source) with its ref, repeat link and a vehicle event. */
    public Defect create(Vehicle v, DefectSource source, DefectCategory category, Severity severity, String description,
                         List<String> photos, String itemKey, String byId, String byName, String riderId, String riderName) {
        long now = System.currentTimeMillis();
        Defect repeat = mongo.findOne(new Query(Criteria.where("vehicleId").is(v.getId()).and("category").is(category)
                .and("status").is(DefectStatus.CLOSED).and("closedAt").gte(now - REPEAT_WINDOW_MS))
                .with(Sort.by(Sort.Direction.DESC, "closedAt")), Defect.class);
        Defect d = Defect.builder()
                .companyId(v.getCompanyId())
                .ref(refs.next("DF", v.getCompanyId()))
                .vehicleId(v.getId())
                .assetId(v.getAssetId())
                .officeId(v.getOfficeId())
                .reportedById(byId)
                .reportedByName(byName)
                .reportedAt(now)
                .source(source)
                .category(category)
                .severity(severity)
                .description(description)
                .photos(photos)
                .itemKey(itemKey)
                .riderId(riderId)
                .riderName(riderName)
                .status(DefectStatus.OPEN)
                .repeatOfId(repeat == null ? null : repeat.getId())
                .build();
        d = mongo.insert(d);
        events.add(v, EventKind.DEFECT, d.getRef() + " reported (" + FleetRules.label(severity) + ", "
                + FleetRules.label(category) + "): " + description, byId, byName);
        return d;
    }

    /** True when the vehicle already has an OPEN defect for this checklist item. */
    public boolean hasOpenForItem(String vehicleId, String itemKey) {
        return mongo.exists(new Query(Criteria.where("vehicleId").is(vehicleId).and("itemKey").is(itemKey)
                .and("status").is(DefectStatus.OPEN)), Defect.class);
    }

    public Defect disposition(String id, FleetRequests.DefectDispositionBody body) {
        FleetAccess.Caller c = access.staff();
        Defect d = defect(c, id);
        if (body == null || body.getDisposition() == null) throw FleetAccess.bad("disposition", "Choose what happens to the vehicle.");
        if (d.getStatus() == DefectStatus.CLOSED) throw FleetAccess.conflict("Defect " + d.getRef() + " is already closed.");
        Severity severity = body.getSeverity() != null ? body.getSeverity() : d.getSeverity();
        if (FleetRules.mustRemoveFromService(severity, d.getCategory()) && body.getDisposition() != DefectDisposition.REMOVE_FROM_SERVICE) {
            throw FleetAccess.conflict("A " + FleetRules.label(severity) + " " + FleetRules.label(d.getCategory())
                    + " defect must be removed from service.");
        }
        d.setSeverity(severity);
        d.setDisposition(body.getDisposition());
        d.setDispositionByName(c.name());
        d.setDispositionNote(body.getNote());
        mongo.save(d);
        Vehicle v = core.vehicleById(d.getVehicleId());
        if (v != null) {
            events.add(v, EventKind.DEFECT, d.getRef() + ": " + FleetRules.label(body.getDisposition())
                    + (FleetAccess.blank(body.getNote()) ? "" : " (" + body.getNote() + ")"), c.id(), c.name());
            if (body.getDisposition() == DefectDisposition.REMOVE_FROM_SERVICE) {
                String reason = "Defect " + d.getRef() + " removed from service";
                if (core.takeOffRoad(v, reason, c.id(), c.name())) notifyRiderOfVehicle(v, reason);
            } else if (body.getDisposition() == DefectDisposition.RESTRICTED && v.getStatus() == VehicleStatus.ACTIVE) {
                core.setStatus(v, VehicleStatus.RESTRICTED, "Restricted use: defect " + d.getRef(), c.id(), c.name());
            }
        }
        return d;
    }

    public Defect close(String id, FleetRequests.NoteBody body) {
        FleetAccess.Caller c = access.staff();
        Defect d = defect(c, id);
        String note = body == null ? null : body.getNote();
        if (d.getStatus() == DefectStatus.CLOSED) throw FleetAccess.conflict("Defect " + d.getRef() + " is already closed.");
        if (d.getWorkOrderId() != null) {
            WorkOrder wo = mongo.findById(d.getWorkOrderId(), WorkOrder.class);
            if (wo != null && wo.getStatus() != WorkOrderStatus.VERIFIED && wo.getStatus() != WorkOrderStatus.CANCELLED) {
                throw FleetAccess.conflict("A defect is closed with repair evidence, not deleted. Verify work order "
                        + wo.getRef() + " first.");
            }
        } else if (d.getDisposition() == DefectDisposition.REMOVE_FROM_SERVICE && FleetAccess.blank(note)) {
            throw FleetAccess.bad("note", "Say how this defect was resolved.");
        }
        closeDefect(d, note, c.id(), c.name());
        return d;
    }

    private void closeDefect(Defect d, String note, String byId, String byName) {
        d.setStatus(DefectStatus.CLOSED);
        d.setClosedAt(System.currentTimeMillis());
        d.setClosedByName(byName);
        d.setCloseNote(note);
        mongo.save(d);
        Vehicle v = core.vehicleById(d.getVehicleId());
        events.add(v, EventKind.DEFECT, d.getRef() + " closed" + (FleetAccess.blank(note) ? "" : ": " + note), byId, byName);
    }

    private Defect defect(FleetAccess.Caller c, String id) {
        Defect d = id == null ? null : mongo.findById(id, Defect.class);
        if (d == null || !access.canSee(c, d.getCompanyId(), d.getOfficeId())) throw FleetAccess.notFound("Defect not found");
        return d;
    }

    // =================== Work orders ===================

    public List<WorkOrder> listWorkOrders(String status, String vehicleId, String officeId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!FleetAccess.blank(status)) cr.and("status").is(parse(WorkOrderStatus.class, status, "status"));
        if (!FleetAccess.blank(vehicleId)) cr.and("vehicleId").is(vehicleId);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(500), WorkOrder.class);
    }

    public WorkOrder createWorkOrder(FleetRequests.WorkOrderBody body) {
        FleetAccess.Caller c = access.staff();
        if (body == null || FleetAccess.blank(body.getVehicleId())) throw FleetAccess.bad("vehicleId", "Choose the vehicle.");
        if (body.getKind() == null) throw FleetAccess.bad("kind", "Choose the kind of work.");
        if (FleetAccess.blank(body.getDescription())) throw FleetAccess.bad("description", "Describe the work.");
        if (body.getQuoteAmount() != null && body.getQuoteAmount() < 0) throw FleetAccess.bad("quoteAmount", "Enter 0 or more.");
        Vehicle v = core.vehicle(c, body.getVehicleId());
        List<String> defectIds = body.getDefectIds() == null ? List.of() : body.getDefectIds().stream().filter(Objects::nonNull).distinct().toList();
        List<Defect> defects = new ArrayList<>();
        for (String did : defectIds) {
            Defect d = mongo.findById(did, Defect.class);
            if (d == null || !v.getId().equals(d.getVehicleId())) throw FleetAccess.bad("defectIds", "Defect " + did + " isn't on this vehicle.");
            if (d.getStatus() == DefectStatus.CLOSED) throw FleetAccess.bad("defectIds", "Defect " + d.getRef() + " is already closed.");
            if (d.getWorkOrderId() != null) {
                WorkOrder other = mongo.findById(d.getWorkOrderId(), WorkOrder.class);
                if (other != null && other.getStatus() != WorkOrderStatus.CANCELLED && other.getStatus() != WorkOrderStatus.VERIFIED) {
                    throw FleetAccess.conflict("Defect " + d.getRef() + " is already on work order " + other.getRef() + ".");
                }
            }
            defects.add(d);
        }
        boolean quoted = body.getQuoteAmount() != null;
        FleetSettings s = settings.forCompany(c.companyId());
        long now = System.currentTimeMillis();
        WorkOrder wo = WorkOrder.builder()
                .companyId(c.companyId())
                .ref(refs.next("WO", c.companyId()))
                .vehicleId(v.getId())
                .assetId(v.getAssetId())
                .officeId(v.getOfficeId())
                .kind(body.getKind())
                .defectIds(defectIds)
                .description(body.getDescription().trim())
                .vendorName(body.getVendorName())
                .vendorPhone(body.getVendorPhone())
                .quoteAmount(body.getQuoteAmount())
                .quoteUrl(body.getQuoteUrl())
                .emergency(body.getEmergency())
                .status(quoted ? WorkOrderStatus.AWAITING_APPROVAL : WorkOrderStatus.REQUESTED)
                .needsAdminApproval(quoted && body.getQuoteAmount() > s.getRepairApprovalLimit())
                .createdAt(now)
                .createdByName(c.name())
                .createdById(c.id())
                .build();
        if (body.getKind() == WorkOrderKind.PREVENTIVE) {
            wo.setServiceDueAt(serviceDueAt(v, s));
            wo.setServiceDueKm(serviceDueKm(v, s));
        }
        wo = mongo.insert(wo);
        for (Defect d : defects) {
            d.setWorkOrderId(wo.getId());
            mongo.save(d);
        }
        events.add(v, EventKind.WORK_ORDER, wo.getRef() + " created (" + FleetRules.label(wo.getKind()) + "): " + wo.getDescription(), c.id(), c.name());
        notifyIfAdminApprovalNeeded(wo);
        return wo;
    }

    public WorkOrder quote(String id, FleetRequests.QuoteBody body) {
        FleetAccess.Caller c = access.staff();
        WorkOrder wo = workOrder(c, id);
        requireStatus(wo, WorkOrderStatus.REQUESTED, WorkOrderStatus.AWAITING_APPROVAL, WorkOrderStatus.REJECTED);
        if (body == null || FleetAccess.blank(body.getVendorName())) throw FleetAccess.bad("vendorName", "Enter the workshop or vendor.");
        if (body.getQuoteAmount() == null || body.getQuoteAmount() < 0) throw FleetAccess.bad("quoteAmount", "Enter the quoted amount.");
        FleetSettings s = settings.forCompany(c.companyId());
        wo.setVendorName(body.getVendorName().trim());
        wo.setVendorPhone(body.getVendorPhone());
        wo.setQuoteAmount(body.getQuoteAmount());
        wo.setQuoteUrl(body.getQuoteUrl());
        wo.setStatus(WorkOrderStatus.AWAITING_APPROVAL);
        wo.setNeedsAdminApproval(body.getQuoteAmount() > s.getRepairApprovalLimit());
        wo.setRejectionReason(null);
        mongo.save(wo);
        event(wo, "quote GHS " + money(body.getQuoteAmount()) + " from " + wo.getVendorName(), c);
        notifyIfAdminApprovalNeeded(wo);
        return wo;
    }

    public WorkOrder decide(String id, FleetRequests.DecisionBody body) {
        FleetAccess.Caller c = access.staff();
        WorkOrder wo = workOrder(c, id);
        requireStatus(wo, WorkOrderStatus.AWAITING_APPROVAL);
        if (body == null || body.getApprove() == null) throw FleetAccess.bad("approve", "Approve or reject the quote.");
        if (wo.isNeedsAdminApproval() && !c.isAdmin()) {
            throw FleetAccess.forbidden("This quote is above the repair approval limit, so an admin must decide.");
        }
        String reason = body.getReason() != null ? body.getReason() : body.getNote();
        if (!body.getApprove() && FleetAccess.blank(reason)) throw FleetAccess.bad("reason", "Say why the quote is rejected.");
        if (body.getApprove()) {
            wo.setStatus(WorkOrderStatus.APPROVED);
            wo.setApprovedByName(c.name());
            wo.setApprovedAt(System.currentTimeMillis());
            wo.setRejectionReason(null);
        } else {
            wo.setStatus(WorkOrderStatus.REJECTED);
            wo.setRejectionReason(reason);
        }
        mongo.save(wo);
        event(wo, body.getApprove() ? "approved" : "rejected: " + reason, c);
        return wo;
    }

    public WorkOrder send(String id, FleetRequests.OdometerBody body) {
        FleetAccess.Caller c = access.staff();
        WorkOrder wo = workOrder(c, id);
        requireStatus(wo, WorkOrderStatus.APPROVED);
        Vehicle v = core.vehicle(c, wo.getVehicleId());
        if (core.openCheckoutForVehicle(v.getId()) != null) {
            throw FleetAccess.conflict("Check the vehicle in before sending it to the workshop.");
        }
        Double km = body == null ? null : body.getOdometerKm();
        checkOdometer(v, km);
        core.raiseOdometer(v, km);
        wo.setStatus(WorkOrderStatus.AT_WORKSHOP);
        wo.setSentAt(System.currentTimeMillis());
        wo.setOdometerKm(km);
        mongo.save(wo);
        updateDefects(wo, DefectStatus.IN_REPAIR);
        core.setStatus(v, VehicleStatus.IN_REPAIR, "At the workshop (" + wo.getRef() + ")", c.id(), c.name());
        event(wo, "sent to the workshop", c);
        return wo;
    }

    public WorkOrder complete(String id, FleetRequests.CompleteBody body) {
        FleetAccess.Caller c = access.staff();
        WorkOrder wo = workOrder(c, id);
        requireStatus(wo, WorkOrderStatus.AT_WORKSHOP);
        if (body == null) throw FleetAccess.bad("labourCost", "Enter the repair details.");
        List<WorkOrder.Part> parts = body.getParts() == null ? List.of() : body.getParts();
        double total = 0;
        for (int i = 0; i < parts.size(); i++) {
            WorkOrder.Part p = parts.get(i);
            if (p == null || FleetAccess.blank(p.getName())) throw FleetAccess.bad("parts." + i + ".name", "Name the part.");
            if (p.getQty() == null || p.getQty() <= 0) throw FleetAccess.bad("parts." + i + ".qty", "Enter a quantity above 0.");
            if (p.getUnitCost() == null || p.getUnitCost() < 0) throw FleetAccess.bad("parts." + i + ".unitCost", "Enter the unit cost.");
            total += p.getQty() * p.getUnitCost();
        }
        double labour = body.getLabourCost() == null ? 0 : body.getLabourCost();
        if (labour < 0) throw FleetAccess.bad("labourCost", "Enter 0 or more.");
        Vehicle v = core.vehicle(c, wo.getVehicleId());
        checkOdometer(v, body.getOdometerKm());
        wo.setParts(parts);
        wo.setLabourCost(labour);
        wo.setTotalCost(Math.round((total + labour) * 100.0) / 100.0);
        wo.setInvoiceUrl(body.getInvoiceUrl());
        wo.setWarrantyUntil(body.getWarrantyUntil());
        if (body.getOdometerKm() != null) wo.setOdometerKm(body.getOdometerKm());
        wo.setReturnedAt(System.currentTimeMillis());
        wo.setStatus(WorkOrderStatus.DONE);
        mongo.save(wo);
        updateDefects(wo, DefectStatus.FIXED);
        event(wo, "work done, total GHS " + money(wo.getTotalCost()), c);
        return wo;
    }

    public WorkOrder verify(String id, FleetRequests.VerifyBody body) {
        FleetAccess.Caller c = access.staff();
        WorkOrder wo = workOrder(c, id);
        requireStatus(wo, WorkOrderStatus.DONE);
        if (body == null || body.getOk() == null) throw FleetAccess.bad("ok", "Say whether the repair is good.");
        if (!body.getOk() && FleetAccess.blank(body.getNote())) throw FleetAccess.bad("note", "Say what still needs fixing.");
        Vehicle v = core.vehicle(c, wo.getVehicleId());
        if (!body.getOk()) {
            wo.setStatus(WorkOrderStatus.AT_WORKSHOP);
            wo.setVerificationNote(body.getNote());
            mongo.save(wo);
            updateDefects(wo, DefectStatus.IN_REPAIR);
            event(wo, "sent back to the workshop: " + body.getNote(), c);
            return wo;
        }
        long now = System.currentTimeMillis();
        wo.setStatus(WorkOrderStatus.VERIFIED);
        wo.setVerifiedByName(c.name());
        wo.setVerifiedAt(now);
        wo.setVerificationNote(body.getNote());
        mongo.save(wo);
        core.raiseOdometer(v, wo.getOdometerKm());
        if (wo.getKind() == WorkOrderKind.PREVENTIVE) {
            v.setLastServiceKm(wo.getOdometerKm() != null ? wo.getOdometerKm() : core.odometer(v));
            v.setLastServiceAt(now);
        }
        core.save(v);
        for (String did : wo.getDefectIds() == null ? List.<String>of() : wo.getDefectIds()) {
            Defect d = mongo.findById(did, Defect.class);
            if (d != null && d.getStatus() != DefectStatus.CLOSED) closeDefect(d, "Repaired under " + wo.getRef(), c.id(), c.name());
        }
        event(wo, "repair verified", c);
        if (v.getStatus() == VehicleStatus.IN_REPAIR || v.getStatus() == VehicleStatus.OUT_OF_SERVICE
                || v.getStatus() == VehicleStatus.RESTRICTED) {
            String block = core.blockReason(v);
            if (block == null) core.setStatus(v, VehicleStatus.ACTIVE, "Repaired under " + wo.getRef(), c.id(), c.name());
            else if (v.getStatus() != VehicleStatus.OUT_OF_SERVICE) core.setStatus(v, VehicleStatus.OUT_OF_SERVICE, block, c.id(), c.name());
        }
        return wo;
    }

    public WorkOrder cancel(String id, FleetRequests.ReasonBody body) {
        FleetAccess.Caller c = access.staff();
        WorkOrder wo = workOrder(c, id);
        requireStatus(wo, WorkOrderStatus.REQUESTED, WorkOrderStatus.AWAITING_APPROVAL, WorkOrderStatus.APPROVED, WorkOrderStatus.REJECTED);
        if (body == null || FleetAccess.blank(body.getReason())) throw FleetAccess.bad("reason", "Say why the work order is cancelled.");
        wo.setStatus(WorkOrderStatus.CANCELLED);
        wo.setCancelReason(body.getReason());
        mongo.save(wo);
        // Linked defects stay open and can go on another work order.
        mongo.updateMulti(new Query(Criteria.where("workOrderId").is(wo.getId()).and("status").ne(DefectStatus.CLOSED)),
                new Update().unset("workOrderId"), Defect.class);
        event(wo, "cancelled: " + body.getReason(), c);
        return wo;
    }

    // ---- helpers ----
    private WorkOrder workOrder(FleetAccess.Caller c, String id) {
        WorkOrder wo = id == null ? null : mongo.findById(id, WorkOrder.class);
        if (wo == null || !access.canSee(c, wo.getCompanyId(), wo.getOfficeId())) throw FleetAccess.notFound("Work order not found");
        return wo;
    }

    private static void requireStatus(WorkOrder wo, WorkOrderStatus... allowed) {
        for (WorkOrderStatus s : allowed) if (wo.getStatus() == s) return;
        throw FleetAccess.conflict("Work order " + wo.getRef() + " is " + FleetRules.label(wo.getStatus()) + ".");
    }

    private void checkOdometer(Vehicle v, Double km) {
        if (km != null && km < core.odometer(v)) {
            throw FleetAccess.bad("odometerKm", "The odometer can't be lower than the last reading (" + Math.round(core.odometer(v)) + " km).");
        }
    }

    private void updateDefects(WorkOrder wo, DefectStatus status) {
        if (wo.getDefectIds() == null || wo.getDefectIds().isEmpty()) return;
        mongo.updateMulti(new Query(Criteria.where("_id").in(wo.getDefectIds()).and("status").ne(DefectStatus.CLOSED)),
                new Update().set("status", status), Defect.class);
    }

    private void event(WorkOrder wo, String text, FleetAccess.Caller c) {
        events.add(core.vehicleById(wo.getVehicleId()), EventKind.WORK_ORDER, wo.getRef() + " " + text, c.id(), c.name());
    }

    private void notifyIfAdminApprovalNeeded(WorkOrder wo) {
        if (wo.getStatus() == WorkOrderStatus.AWAITING_APPROVAL && wo.isNeedsAdminApproval()) {
            notifier.smsAdmins(wo.getCompanyId(), "Work order " + wo.getRef() + " for " + wo.getAssetId() + " needs your approval: quote GHS "
                    + money(wo.getQuoteAmount()) + " (" + wo.getDescription() + ").");
        }
    }

    private void notifyRiderOfVehicle(Vehicle v, String reason) {
        String riderId = v.getCurrentRiderId() != null ? v.getCurrentRiderId() : v.getDefaultRiderId();
        if (riderId == null) return;
        User rider = userRepository.findById(riderId).orElse(null);
        notifier.vehicleOffRoad(rider, v.getAssetId(), reason);
    }

    static String money(Double d) {
        return d == null ? "0.00" : String.format("%.2f", d);
    }

    static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw FleetAccess.bad(field, "Unknown value: " + value);
        }
    }

    /** Date the next service falls due: last service (else acquired/added) + the interval in days. */
    public static Long serviceDueAt(Vehicle v, FleetSettings s) {
        Long base = v.getLastServiceAt() != null ? v.getLastServiceAt() : v.getAcquiredOn() != null ? v.getAcquiredOn() : v.getCreatedAt();
        int days = v.getServiceIntervalDays() != null ? v.getServiceIntervalDays() : s.getDefaultServiceIntervalDays();
        return base == null ? null : base + days * FleetRules.DAY_MS;
    }

    /** Odometer at which the next service falls due. */
    public static Double serviceDueKm(Vehicle v, FleetSettings s) {
        double base = v.getLastServiceKm() != null ? v.getLastServiceKm() : 0;
        int km = v.getServiceIntervalKm() != null ? v.getServiceIntervalKm() : s.getDefaultServiceIntervalKm();
        return base + km;
    }
}
