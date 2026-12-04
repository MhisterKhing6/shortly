package shortly.mandmcorp.dev.shortly.service.fleet;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetDocument;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.CheckoutStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectSource;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Disposition;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.InspectionPolicy;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.InspectionStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.ItemResult;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;
import shortly.mandmcorp.dev.shortly.utils.BusinessDay;

/** Part D: daily inspection, readiness, check-out and check-in, plus the readiness gate used by parcel assignment. */
@Service
@RequiredArgsConstructor
public class InspectionService {

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetEventService events;
    private final FleetSettingsService settings;
    private final DefectService defects;
    private final FleetNotifier notifier;
    private final UserRepository userRepository;

    /** Turns the assignment gate off entirely (emergency switch). */
    @Value("${shortly.fleet.assignment-gate:true}")
    private boolean gateEnabled = true;

    // =================== Inspections ===================

    public Inspection submit(FleetRequests.InspectionBody b) {
        FleetAccess.Caller c = access.caller();
        if (!c.isRider()) throw FleetAccess.forbidden("Only the rider submits the daily inspection.");
        if (b == null || FleetAccess.blank(b.getVehicleId())) throw FleetAccess.bad("vehicleId", "Choose the vehicle you are inspecting.");
        Vehicle v = core.vehicle(c, b.getVehicleId());
        Map<String, String> errors = new java.util.LinkedHashMap<>(FleetRules.validateInspection(b.getItems(), b.getReadiness()));
        if (b.getOdometerKm() == null) errors.put("odometerKm", "Enter the odometer reading.");
        else if (b.getOdometerKm() < core.odometer(v)) errors.put("odometerKm", "The odometer can't be lower than the last reading (" + Math.round(core.odometer(v)) + " km).");
        if (b.getFuelLevel() == null) errors.put("fuelLevel", "Choose the fuel level.");
        if (!errors.isEmpty()) throw new FieldValidationException(errors);
        VehicleCheckout open = core.openCheckoutForVehicle(v.getId());
        if (open != null && !open.getRiderId().equals(c.id())) {
            throw FleetAccess.conflict("This vehicle is checked out to " + open.getRiderName() + ".");
        }
        if (v.getStatus() == VehicleStatus.IN_TRANSIT || v.getStatus() == VehicleStatus.PENDING_DISPOSAL || v.getStatus() == VehicleStatus.DISPOSED) {
            throw FleetAccess.conflict("This vehicle is " + FleetRules.label(v.getStatus()) + " and can't be inspected for work.");
        }

        Disposition disposition = FleetRules.disposition(b.getItems());
        long now = System.currentTimeMillis();
        Inspection insp = mongo.insert(Inspection.builder()
                .companyId(c.companyId())
                .vehicleId(v.getId())
                .assetId(v.getAssetId())
                .riderId(c.id())
                .riderName(c.name())
                .officeId(v.getOfficeId())
                .at(now)
                .date(BusinessDay.today().toString())
                .odometerKm(b.getOdometerKm())
                .fuelLevel(b.getFuelLevel())
                .items(b.getItems())
                .readiness(b.getReadiness())
                .notes(b.getNotes())
                .disposition(disposition)
                .status(InspectionStatus.SUBMITTED)
                .build());

        List<String> defectIds = new ArrayList<>();
        for (Inspection.Item item : b.getItems()) {
            if (item.getResult() != ItemResult.FAIL && item.getResult() != ItemResult.MONITOR) continue;
            if (defects.hasOpenForItem(v.getId(), item.getKey())) continue;
            Defect d = defects.create(v, DefectSource.INSPECTION, FleetRules.categoryForItem(item.getKey()),
                    FleetRules.severityForItem(item.getKey(), item.getResult()),
                    item.getKey().replace('_', ' ') + ": " + item.getNote(),
                    item.getPhotoUrl() == null ? null : List.of(item.getPhotoUrl()), item.getKey(), c.id(), c.name(), c.id(), c.name());
            defectIds.add(d.getId());
        }
        insp.setDefectIds(defectIds);
        mongo.save(insp);

        core.raiseOdometer(v, b.getOdometerKm());
        core.save(v);
        events.add(v, EventKind.INSPECTION, "Daily inspection by " + c.name() + ": " + FleetRules.label(disposition), c.id(), c.name());
        if (disposition == Disposition.DO_NOT_DISPATCH) {
            notifier.smsManagers(v.getOfficeId(), c.name() + "'s inspection of " + v.getAssetId()
                    + " failed (do not dispatch). Please check it in the fleet screen.");
        }
        return insp;
    }

    public List<Inspection> list(String date, String vehicleId, String riderId, String status, String officeId) {
        FleetAccess.Caller c = access.caller();
        Criteria cr = FleetAccess.companyCriteria(c);
        if (c.isRider()) cr.and("riderId").is(c.id());
        else {
            String office = access.officeFilter(c, officeId);
            if (office != null) cr.and("officeId").is(office);
            if (!FleetAccess.blank(riderId)) cr.and("riderId").is(riderId);
        }
        if (!FleetAccess.blank(date)) cr.and("date").is(BusinessDay.parse(date).toString());
        if (!FleetAccess.blank(vehicleId)) cr.and("vehicleId").is(vehicleId);
        if (!FleetAccess.blank(status)) cr.and("status").is(DefectService.parse(InspectionStatus.class, status, "status"));
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "at")).limit(500), Inspection.class);
    }

    public Inspection verify(String id, FleetRequests.DecisionBody b) {
        FleetAccess.Caller c = access.staff();
        Inspection insp = id == null ? null : mongo.findById(id, Inspection.class);
        if (insp == null || !access.canSee(c, insp.getCompanyId(), insp.getOfficeId())) throw FleetAccess.notFound("Inspection not found");
        if (insp.getStatus() != InspectionStatus.SUBMITTED) throw FleetAccess.conflict("This inspection is already " + FleetRules.label(insp.getStatus()) + ".");
        if (b == null || b.getApprove() == null) throw FleetAccess.bad("approve", "Approve or reject the inspection.");
        String note = b.getNote() != null ? b.getNote() : b.getReason();
        if (!b.getApprove() && FleetAccess.blank(note)) throw FleetAccess.bad("note", "Say why the inspection is rejected.");
        insp.setStatus(b.getApprove() ? InspectionStatus.VERIFIED : InspectionStatus.REJECTED);
        insp.setVerifiedByName(c.name());
        insp.setVerifiedAt(System.currentTimeMillis());
        insp.setVerifierNote(note);
        mongo.save(insp);
        Vehicle v = core.vehicleById(insp.getVehicleId());
        User rider = userRepository.findById(insp.getRiderId()).orElse(null);
        events.add(v, EventKind.INSPECTION, "Inspection of " + insp.getRiderName() + " " + (b.getApprove() ? "verified" : "rejected")
                + (FleetAccess.blank(note) ? "" : ": " + note), c.id(), c.name());
        if (b.getApprove() && insp.getDisposition() == Disposition.DO_NOT_DISPATCH && v != null) {
            core.takeOffRoad(v, "Failed daily inspection", c.id(), c.name());
            notifier.vehicleOffRoad(rider, v.getAssetId(), "Failed daily inspection");
        } else if (!b.getApprove()) {
            notifier.vehicleOffRoad(rider, insp.getAssetId(), "Inspection rejected: " + note);
        }
        return insp;
    }

    /** Today's latest inspection of a rider, or null. */
    public Inspection todaysInspection(String riderId) {
        return mongo.findOne(new Query(Criteria.where("riderId").is(riderId).and("date").is(BusinessDay.today().toString()))
                .with(Sort.by(Sort.Direction.DESC, "at")), Inspection.class);
    }

    // =================== Readiness ===================

    public record InspectionRef(String id, Disposition disposition, InspectionStatus status, long at) {}
    public record CheckoutRef(String id, Long outAt, boolean afterHoursApproved) {}
    public record LicenceRef(Long expiresOn) {}
    public record ReadinessRow(String riderId, String riderName, String phoneNumber, String vehicleId, String assetId,
                               VehicleStatus vehicleStatus, InspectionRef inspection, CheckoutRef checkout,
                               LicenceRef licence, List<DocType> vehicleDocsBlocking) {}

    public List<ReadinessRow> readiness(String officeId) {
        FleetAccess.Caller c = access.staff();
        String office = access.officeFilter(c, officeId);
        List<ReadinessRow> rows = new ArrayList<>();
        for (User r : core.activeRiders(c.companyId(), office)) rows.add(row(r, null));
        rows.sort(java.util.Comparator.comparing(ReadinessRow::riderName, java.util.Comparator.nullsLast(String::compareToIgnoreCase)));
        return rows;
    }

    /** Readiness row of one rider. {@code forVehicle} overrides the vehicle (check-out of a chosen vehicle). */
    public ReadinessRow row(User rider, Vehicle forVehicle) {
        VehicleCheckout open = core.openCheckoutForRider(rider.getUserId());
        Vehicle v = forVehicle != null ? forVehicle : core.riderVehicle(rider.getUserId(), rider.getCompanyId());
        if (v != null) core.withDocs(v);
        Inspection insp = todaysInspection(rider.getUserId());
        FleetDocument licence = core.currentLicence(rider.getUserId());
        return new ReadinessRow(rider.getUserId(), rider.getName(), rider.getPhoneNumber(),
                v == null ? null : v.getId(), v == null ? null : v.getAssetId(), v == null ? null : v.getStatus(),
                insp == null ? null : new InspectionRef(insp.getId(), insp.getDisposition(), insp.getStatus(), insp.getAt()),
                open == null ? null : new CheckoutRef(open.getId(), open.getOutAt(), open.isAfterHoursApproved()),
                licence == null ? null : new LicenceRef(licence.getExpiresOn()),
                v == null ? List.of() : v.getDocsBlocking());
    }

    public FleetRules.Readiness evaluate(ReadinessRow row, FleetSettings s, boolean ignoreCheckout) {
        boolean checkedOut = row.checkout() != null && row.vehicleId() != null
                && Objects.equals(row.vehicleId(), checkoutVehicle(row.checkout().id()));
        return FleetRules.evaluate(new FleetRules.ReadinessInput(row.vehicleId(), row.vehicleStatus(),
                row.inspection() == null ? null : row.inspection().status(),
                row.inspection() == null ? null : row.inspection().disposition(),
                checkedOut, row.licence() != null, row.licence() == null ? null : row.licence().expiresOn(),
                row.vehicleDocsBlocking(), System.currentTimeMillis(), s.getExpiryReminderDays(), ignoreCheckout));
    }

    private String checkoutVehicle(String checkoutId) {
        VehicleCheckout co = mongo.findById(checkoutId, VehicleCheckout.class);
        return co == null ? null : co.getVehicleId();
    }

    /** Result of the dispatch gate. {@code override} = rider isn't ready but the WARN policy let it through. */
    public record GateResult(boolean override, List<String> blockers) {}

    /**
     * Part D assignment gate. Applies only when the rider's station has vehicles on the fleet register,
     * so stations that haven't started using fleet records keep working. BLOCK → 409; WARN → allowed, flagged.
     */
    public GateResult assignmentGate(User rider) {
        if (!gateEnabled || rider == null) return new GateResult(false, List.of());
        String office = FleetCore.riderOffice(rider);
        boolean stationUsesFleet = mongo.exists(new Query(Criteria.where("companyId").is(rider.getCompanyId())
                .and("officeId").is(office).and("status").ne(VehicleStatus.DISPOSED)), Vehicle.class);
        if (!stationUsesFleet) return new GateResult(false, List.of());
        FleetSettings s = settings.forCompany(rider.getCompanyId());
        FleetRules.Readiness r = evaluate(row(rider, null), s, false);
        if (r.ready()) return new GateResult(false, List.of());
        if (s.getInspectionPolicy() == InspectionPolicy.BLOCK) {
            throw FleetAccess.conflict(rider.getName() + " can't take parcels yet: " + String.join("; ", r.blockers()) + ".");
        }
        return new GateResult(true, r.blockers());
    }

    // =================== Check-out and check-in ===================

    public VehicleCheckout checkout(FleetRequests.CheckoutBody b) {
        FleetAccess.Caller c = access.staff();
        if (b == null || FleetAccess.blank(b.getVehicleId())) throw FleetAccess.bad("vehicleId", "Choose the vehicle.");
        if (FleetAccess.blank(b.getRiderId())) throw FleetAccess.bad("riderId", "Choose the rider.");
        Vehicle v = core.vehicle(c, b.getVehicleId());
        User rider = core.rider(c, b.getRiderId());
        if (rider.getOfficeIds() == null || !rider.getOfficeIds().contains(v.getOfficeId())) {
            throw FleetAccess.bad("riderId", rider.getName() + " works at another station.");
        }
        // 1. One open check-out per vehicle and per rider.
        VehicleCheckout vOpen = core.openCheckoutForVehicle(v.getId());
        if (vOpen != null) throw FleetAccess.conflict(v.getAssetId() + " is already checked out to " + vOpen.getRiderName() + ".");
        VehicleCheckout rOpen = core.openCheckoutForRider(rider.getUserId());
        if (rOpen != null) throw FleetAccess.conflict(rider.getName() + " already has " + rOpen.getAssetId()
                + " checked out. Riders can't swap vehicles informally; check it in first.");
        // 2. Vehicle fit for the road.
        if (v.getStatus() != VehicleStatus.ACTIVE && v.getStatus() != VehicleStatus.RESTRICTED) {
            throw FleetAccess.conflict(v.getAssetId() + " is " + FleetRules.label(v.getStatus()) + " and can't be checked out.");
        }
        if (!v.getDocsBlocking().isEmpty()) {
            throw FleetAccess.conflict(v.getAssetId() + " has expired or missing documents: "
                    + String.join(", ", v.getDocsBlocking().stream().map(FleetRules::label).toList()) + ".");
        }
        // 3. Odometer.
        if (b.getOdometerKm() == null) throw FleetAccess.bad("odometerKm", "Enter the odometer reading.");
        if (b.getOdometerKm() < core.odometer(v)) {
            throw FleetAccess.bad("odometerKm", "The odometer can't be lower than the last reading (" + Math.round(core.odometer(v)) + " km).");
        }
        if (b.getFuelLevel() == null) throw FleetAccess.bad("fuelLevel", "Choose the fuel level.");
        // 4. After-hours window.
        FleetSettings s = settings.forCompany(c.companyId());
        if (FleetRules.inWindow(LocalTime.now(BusinessDay.ZONE), s.getAfterHoursStart(), s.getAfterHoursEnd())) {
            Map<String, String> errors = new java.util.LinkedHashMap<>();
            if (!b.isAfterHoursApproved()) errors.put("afterHoursApproved", "This is after hours (" + s.getAfterHoursStart() + "–" + s.getAfterHoursEnd() + "); confirm it is approved.");
            if (FleetAccess.blank(b.getAfterHoursReason())) errors.put("afterHoursReason", "Give the reason for after-hours use.");
            if (!errors.isEmpty()) throw new FieldValidationException(errors);
        }
        // 5. Rider readiness for this vehicle, ignoring the check-out being created.
        FleetRules.Readiness r = evaluate(row(rider, v), s, true);
        String override = null;
        if (!r.ready()) {
            if (s.getInspectionPolicy() == InspectionPolicy.BLOCK) {
                throw FleetAccess.conflict("Can't check out: " + String.join("; ", r.blockers()) + ".");
            }
            if (FleetAccess.blank(b.getOverride())) {
                throw FleetAccess.bad("override", "Not ready (" + String.join("; ", r.blockers()) + "). Give a reason to check out anyway.");
            }
            override = b.getOverride().trim();
        }
        Inspection insp = todaysInspection(rider.getUserId());
        long now = System.currentTimeMillis();
        VehicleCheckout co;
        try {
            co = mongo.insert(VehicleCheckout.builder()
                    .companyId(c.companyId())
                    .vehicleId(v.getId())
                    .assetId(v.getAssetId())
                    .riderId(rider.getUserId())
                    .riderName(rider.getName())
                    .officeId(v.getOfficeId())
                    .inspectionId(!FleetAccess.blank(b.getInspectionId()) ? b.getInspectionId() : insp == null ? null : insp.getId())
                    .status(CheckoutStatus.OUT)
                    .date(BusinessDay.today().toString())
                    .outAt(now)
                    .outOdometerKm(b.getOdometerKm())
                    .outFuelLevel(b.getFuelLevel())
                    .outCondition(b.getCondition())
                    .keysIssued(b.isKeysIssued())
                    .equipment(b.getEquipment())
                    .afterHoursApproved(b.isAfterHoursApproved())
                    .afterHoursReason(b.getAfterHoursReason())
                    .override(override)
                    .issuedById(c.id())
                    .issuedByName(c.name())
                    .build());
        } catch (DuplicateKeyException e) {
            throw FleetAccess.conflict("This vehicle or rider was just checked out by someone else; reload and try again.");
        }
        core.raiseOdometer(v, b.getOdometerKm());
        v.setCurrentRiderId(rider.getUserId());
        v.setCurrentRiderName(rider.getName());
        core.save(v);
        events.add(v, EventKind.CHECKOUT, "Checked out to " + rider.getName() + " at " + Math.round(b.getOdometerKm()) + " km"
                + (override != null ? " (override: " + override + ")" : ""), c.id(), c.name());
        return co;
    }

    public VehicleCheckout checkin(String id, FleetRequests.ReturnBody b) {
        FleetAccess.Caller c = access.staff();
        VehicleCheckout co = id == null ? null : mongo.findById(id, VehicleCheckout.class);
        if (co == null || !access.canSee(c, co.getCompanyId(), co.getOfficeId())) throw FleetAccess.notFound("Check-out not found");
        if (co.getStatus() == CheckoutStatus.RETURNED) throw FleetAccess.conflict("This vehicle was already checked in.");
        if (b == null || b.getOdometerKm() == null) throw FleetAccess.bad("odometerKm", "Enter the odometer reading.");
        if (b.getOdometerKm() < co.getOutOdometerKm()) {
            throw FleetAccess.bad("odometerKm", "The odometer can't be lower than at check-out (" + Math.round(co.getOutOdometerKm()) + " km).");
        }
        if (b.getFuelLevel() == null) throw FleetAccess.bad("fuelLevel", "Choose the fuel level.");
        if (b.getKeysReturned() == null) throw FleetAccess.bad("keysReturned", "Say whether the keys were returned.");
        if (b.getNewDamage() != null) {
            if (b.getNewDamage().getCategory() == null) throw FleetAccess.bad("newDamage.category", "Choose the damage category.");
            if (FleetAccess.blank(b.getNewDamage().getDescription())) throw FleetAccess.bad("newDamage.description", "Describe the damage.");
        }
        Vehicle v = core.vehicleById(co.getVehicleId());
        co.setStatus(CheckoutStatus.RETURNED);
        co.setInAt(System.currentTimeMillis());
        co.setInOdometerKm(b.getOdometerKm());
        co.setInFuelLevel(b.getFuelLevel());
        co.setInCondition(b.getCondition());
        co.setKeysReturned(b.getKeysReturned());
        co.setReceivedById(c.id());
        co.setReceivedByName(c.name());
        if (v != null && b.getNewDamage() != null) {
            Severity sev = b.getNewDamage().getSeverity() == null ? Severity.MEDIUM : b.getNewDamage().getSeverity();
            Defect d = defects.create(v, DefectSource.CHECK_IN, b.getNewDamage().getCategory(), sev,
                    b.getNewDamage().getDescription().trim(), null, null, c.id(), c.name(), co.getRiderId(), co.getRiderName());
            co.setNewDefectId(d.getId());
        }
        mongo.save(co);
        if (v != null) {
            core.raiseOdometer(v, b.getOdometerKm());
            if (Objects.equals(v.getCurrentRiderId(), co.getRiderId())) {
                v.setCurrentRiderId(null);
                v.setCurrentRiderName(null);
            }
            core.save(v);
            events.add(v, EventKind.CHECKOUT, "Checked in from " + co.getRiderName() + " at " + Math.round(b.getOdometerKm()) + " km"
                    + (Boolean.FALSE.equals(b.getKeysReturned()) ? " (keys NOT returned)" : ""), c.id(), c.name());
        }
        return co;
    }

    public List<VehicleCheckout> checkouts(String date, String status, String officeId, String vehicleId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!FleetAccess.blank(date)) cr.and("date").is(BusinessDay.parse(date).toString());
        if (!FleetAccess.blank(status)) cr.and("status").is(DefectService.parse(CheckoutStatus.class, status, "status"));
        if (!FleetAccess.blank(vehicleId)) cr.and("vehicleId").is(vehicleId);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "outAt")).limit(500), VehicleCheckout.class);
    }
}
