package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetDocument;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectCategory;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectSource;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DisposalStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.OwnerType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.TransferStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FuelEntry;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleDisposal;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleEvent;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleTransfer;
import shortly.mandmcorp.dev.shortly.model.fleet.WorkOrder;

/** Part C: vehicles, status, detail, documents, transfers and disposal. */
@Service
@RequiredArgsConstructor
public class VehicleService {

    private static final int DETAIL_LIMIT = 50;

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetEventService events;
    private final DefectService defects;

    /** Read-only view of a vehicle with everything recorded against it. */
    public record VehicleDetail(Vehicle vehicle, List<FleetDocument> documents, List<Inspection> inspections,
                                List<VehicleCheckout> checkouts, List<Defect> defects, List<WorkOrder> workOrders,
                                List<FuelEntry> fuel, List<Incident> incidents, List<VehicleTransfer> transfers,
                                VehicleDisposal disposal, List<VehicleEvent> events) {}

    // =================== Vehicles ===================

    public List<Vehicle> list(String status, String q, String officeId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!FleetAccess.blank(status)) cr.and("status").is(DefectService.parse(VehicleStatus.class, status, "status"));
        else cr.and("status").ne(VehicleStatus.DISPOSED);
        Query query = new Query(cr);
        if (!FleetAccess.blank(q)) {
            Pattern p = Pattern.compile(Pattern.quote(q.trim()), Pattern.CASE_INSENSITIVE);
            query.addCriteria(new Criteria().orOperator(Criteria.where("assetId").regex(p), Criteria.where("plateNumber").regex(p),
                    Criteria.where("make").regex(p), Criteria.where("model").regex(p)));
        }
        return core.withDocs(mongo.find(query.with(Sort.by("assetId")), Vehicle.class));
    }

    public VehicleDetail detail(String id) {
        FleetAccess.Caller c = access.staff();
        Vehicle v = core.vehicle(c, id);
        Query byVehicle = new Query(Criteria.where("vehicleId").is(id));
        List<FleetDocument> docs = mongo.find(new Query(Criteria.where("ownerType").is(OwnerType.VEHICLE).and("ownerId").is(id))
                .with(Sort.by(Sort.Direction.DESC, "verifiedAt")).limit(DETAIL_LIMIT), FleetDocument.class);
        VehicleDisposal disposal = mongo.findOne(Query.of(byVehicle).with(Sort.by(Sort.Direction.DESC, "requestedAt")), VehicleDisposal.class);
        return new VehicleDetail(v, docs,
                newest(byVehicle, "at", Inspection.class),
                newest(byVehicle, "outAt", VehicleCheckout.class),
                newest(byVehicle, "reportedAt", Defect.class),
                newest(byVehicle, "createdAt", WorkOrder.class),
                newest(byVehicle, "at", FuelEntry.class),
                newest(byVehicle, "at", Incident.class),
                newest(byVehicle, "sentAt", VehicleTransfer.class),
                disposal,
                events.latest(id, DETAIL_LIMIT));
    }

    private <T> List<T> newest(Query base, String field, Class<T> type) {
        return mongo.find(Query.of(base).with(Sort.by(Sort.Direction.DESC, field)).limit(DETAIL_LIMIT), type);
    }

    public Vehicle create(FleetRequests.VehicleBody b) {
        FleetAccess.Caller c = access.staff();
        if (b == null) throw FleetAccess.bad("assetId", "Enter the vehicle details.");
        Map<String, String> errors = new LinkedHashMap<>();
        if (FleetAccess.blank(b.getAssetId())) errors.put("assetId", "Enter the asset ID, for example MM-MC-001.");
        if (b.getType() == null) errors.put("type", "Choose the vehicle type.");
        if (FleetAccess.blank(b.getMake())) errors.put("make", "Enter the make.");
        if (FleetAccess.blank(b.getModel())) errors.put("model", "Enter the model.");
        if (FleetAccess.blank(b.getPlateNumber())) errors.put("plateNumber", "Enter the plate number.");
        String officeId = c.isAdmin() ? b.getOfficeId() : c.officeId();
        if (FleetAccess.blank(officeId)) errors.put("officeId", "Choose the station.");
        if (b.getOdometerKm() != null && b.getOdometerKm() < 0) errors.put("odometerKm", "Enter 0 or more.");
        if (!errors.isEmpty()) throw new FieldValidationException(errors);
        Office office = core.office(officeId);
        if (office == null || !Objects.equals(office.getCompanyId(), c.companyId())) throw FleetAccess.bad("officeId", "Station not found.");
        checkUnique(c, b.getAssetId().trim(), b.getPlateNumber().trim(), null);

        long now = System.currentTimeMillis();
        Vehicle v = Vehicle.builder()
                .companyId(c.companyId())
                .officeId(officeId)
                .officeName(office.getName())
                .status(VehicleStatus.ACTIVE)
                .odometerKm(b.getOdometerKm() == null ? 0.0 : b.getOdometerKm())
                .createdAt(now)
                .updatedAt(now)
                .createdById(c.id())
                .createdByName(c.name())
                .build();
        apply(c, v, b);
        try {
            v = mongo.insert(v);
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
        events.add(v, EventKind.STATUS, "Vehicle added at " + office.getName(), c.id(), c.name(), VehicleStatus.ACTIVE);
        return core.withDocs(v);
    }

    public Vehicle update(String id, FleetRequests.VehicleBody b) {
        FleetAccess.Caller c = access.staff();
        Vehicle v = core.vehicle(c, id);
        if (b == null) return v;
        if (b.getOfficeId() != null && !b.getOfficeId().equals(v.getOfficeId())) {
            throw FleetAccess.bad("officeId", "Move a vehicle to another station with a transfer.");
        }
        if (b.getOdometerKm() != null && b.getOdometerKm() < core.odometer(v)) {
            throw FleetAccess.bad("odometerKm", "The odometer can't be lower than the current reading (" + Math.round(core.odometer(v)) + " km).");
        }
        if (b.getAssetId() != null && FleetAccess.blank(b.getAssetId())) throw FleetAccess.bad("assetId", "Enter the asset ID.");
        if (b.getPlateNumber() != null && FleetAccess.blank(b.getPlateNumber())) throw FleetAccess.bad("plateNumber", "Enter the plate number.");
        checkUnique(c, b.getAssetId() == null ? null : b.getAssetId().trim(), b.getPlateNumber() == null ? null : b.getPlateNumber().trim(), v.getId());
        apply(c, v, b);
        core.raiseOdometer(v, b.getOdometerKm());
        try {
            return core.save(v);
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
    }

    /** Copies editable fields that were sent (null = leave as is). */
    private void apply(FleetAccess.Caller c, Vehicle v, FleetRequests.VehicleBody b) {
        if (b.getAssetId() != null) v.setAssetId(b.getAssetId().trim());
        if (b.getType() != null) v.setType(b.getType());
        if (b.getMake() != null) v.setMake(b.getMake().trim());
        if (b.getModel() != null) v.setModel(b.getModel().trim());
        if (b.getYear() != null) v.setYear(b.getYear());
        if (b.getColour() != null) v.setColour(b.getColour());
        if (b.getPlateNumber() != null) v.setPlateNumber(b.getPlateNumber().trim().toUpperCase());
        if (b.getChassisNumber() != null) v.setChassisNumber(b.getChassisNumber());
        if (b.getEngineNumber() != null) v.setEngineNumber(b.getEngineNumber());
        if (b.getAcquiredOn() != null) v.setAcquiredOn(b.getAcquiredOn());
        if (b.getPurchasePrice() != null) v.setPurchasePrice(b.getPurchasePrice());
        if (b.getOwnership() != null) v.setOwnership(b.getOwnership());
        if (b.getFinancier() != null) v.setFinancier(b.getFinancier());
        if (b.getTrackerId() != null) v.setTrackerId(b.getTrackerId());
        if (b.getTrackerImei() != null) v.setTrackerImei(b.getTrackerImei());
        if (b.getLastServiceKm() != null) v.setLastServiceKm(b.getLastServiceKm());
        if (b.getLastServiceAt() != null) v.setLastServiceAt(b.getLastServiceAt());
        if (b.getServiceIntervalKm() != null) v.setServiceIntervalKm(b.getServiceIntervalKm());
        if (b.getServiceIntervalDays() != null) v.setServiceIntervalDays(b.getServiceIntervalDays());
        if (b.getExpectedLifeKm() != null) v.setExpectedLifeKm(b.getExpectedLifeKm());
        if (b.getExpectedLifeMonths() != null) v.setExpectedLifeMonths(b.getExpectedLifeMonths());
        if (b.getPhotos() != null) v.setPhotos(b.getPhotos());
        if (b.getNotes() != null) v.setNotes(b.getNotes());
        if (b.getDefaultRiderId() != null) {
            if (b.getDefaultRiderId().isBlank()) {
                v.setDefaultRiderId(null);
                v.setDefaultRiderName(null);
            } else {
                User rider = core.rider(c, b.getDefaultRiderId());
                String riderOffice = FleetCore.riderOffice(rider);
                if (v.getOfficeId() != null && rider.getOfficeIds() != null && !rider.getOfficeIds().contains(v.getOfficeId())) {
                    throw FleetAccess.bad("defaultRiderId", rider.getName() + " works at another station" + (riderOffice == null ? "." : "."));
                }
                v.setDefaultRiderId(rider.getUserId());
                v.setDefaultRiderName(rider.getName());
            }
        }
    }

    private void checkUnique(FleetAccess.Caller c, String assetId, String plate, String exceptId) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (assetId != null) {
            Criteria cr = FleetAccess.companyCriteria(c).and("assetId").regex("^" + Pattern.quote(assetId) + "$", "i");
            if (exceptId != null) cr.and("_id").ne(exceptId);
            if (mongo.exists(new Query(cr), Vehicle.class)) errors.put("assetId", "Another vehicle already has asset ID " + assetId + ".");
        }
        if (plate != null) {
            Criteria cr = FleetAccess.companyCriteria(c).and("plateNumber").regex("^" + Pattern.quote(plate) + "$", "i");
            if (exceptId != null) cr.and("_id").ne(exceptId);
            if (mongo.exists(new Query(cr), Vehicle.class)) errors.put("plateNumber", "Another vehicle already has plate " + plate + ".");
        }
        if (!errors.isEmpty()) throw new FieldValidationException(errors);
    }

    private static FieldValidationException duplicate() {
        return new FieldValidationException(Map.of("assetId", "Another vehicle already has this asset ID or plate number."));
    }

    public Vehicle changeStatus(String id, FleetRequests.StatusBody body) {
        FleetAccess.Caller c = access.staff();
        Vehicle v = core.vehicle(c, id);
        if (body == null || body.getStatus() == null) throw FleetAccess.bad("status", "Choose the new status.");
        if (FleetAccess.blank(body.getReason())) throw FleetAccess.bad("reason", "Give a reason for the change.");
        VehicleStatus to = body.getStatus();
        if (to == VehicleStatus.IN_TRANSIT || to == VehicleStatus.PENDING_DISPOSAL || to == VehicleStatus.DISPOSED) {
            throw FleetAccess.bad("status", "Use a transfer or disposal for this status.");
        }
        if (v.getStatus() == VehicleStatus.IN_TRANSIT || v.getStatus() == VehicleStatus.PENDING_DISPOSAL || v.getStatus() == VehicleStatus.DISPOSED) {
            throw FleetAccess.conflict("The vehicle is " + FleetRules.label(v.getStatus()) + "; finish the transfer or disposal first.");
        }
        if (to == VehicleStatus.ACTIVE) {
            if (!v.getDocsBlocking().isEmpty()) {
                throw FleetAccess.conflict("Add current documents first: " + String.join(", ",
                        v.getDocsBlocking().stream().map(FleetRules::label).toList()) + ".");
            }
            if (core.hasOpenRemoveFromServiceDefect(v.getId())) {
                throw FleetAccess.conflict("A defect that removes this vehicle from service is still open. Repair and close it first.");
            }
        }
        core.setStatus(v, to, body.getReason().trim(), c.id(), c.name());
        return v;
    }

    // =================== Documents ===================

    public List<FleetDocument> documents(String ownerType, String ownerId, Integer expiringWithinDays, String officeId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!FleetAccess.blank(ownerType)) cr.and("ownerType").is(DefectService.parse(OwnerType.class, ownerType, "ownerType"));
        if (!FleetAccess.blank(ownerId)) cr.and("ownerId").is(ownerId);
        else cr.and("replacedById").is(null);
        if (expiringWithinDays != null) {
            cr.and("expiresOn").ne(null).lte(System.currentTimeMillis() + expiringWithinDays * FleetRules.DAY_MS);
            if (FleetAccess.blank(ownerId)) cr.and("replacedById").is(null);
        }
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.ASC, "expiresOn")).limit(1000), FleetDocument.class);
    }

    public FleetDocument addDocument(FleetRequests.DocumentBody b) {
        FleetAccess.Caller c = access.staff();
        if (b == null || b.getOwnerType() == null) throw FleetAccess.bad("ownerType", "Choose vehicle or rider.");
        if (FleetAccess.blank(b.getOwnerId())) throw FleetAccess.bad("ownerId", "Choose the vehicle or rider.");
        if (b.getDocType() == null) throw FleetAccess.bad("docType", "Choose the document type.");
        if (b.getIssuedOn() != null && b.getExpiresOn() != null && b.getExpiresOn() < b.getIssuedOn()) {
            throw FleetAccess.bad("expiresOn", "The expiry date is before the issue date.");
        }
        String ownerName, officeId;
        Vehicle vehicle = null;
        if (b.getOwnerType() == OwnerType.VEHICLE) {
            if (b.getDocType() == shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType.DRIVING_LICENCE) {
                throw FleetAccess.bad("docType", "A driving licence belongs to a rider.");
            }
            vehicle = core.vehicle(c, b.getOwnerId());
            ownerName = vehicle.getAssetId() + (vehicle.getPlateNumber() != null ? " (" + vehicle.getPlateNumber() + ")" : "");
            officeId = vehicle.getOfficeId();
        } else {
            User rider = core.rider(c, b.getOwnerId());
            ownerName = rider.getName();
            officeId = FleetCore.riderOffice(rider);
        }
        FleetDocument old = null;
        if (!FleetAccess.blank(b.getReplacesId())) {
            old = mongo.findById(b.getReplacesId(), FleetDocument.class);
            if (old == null || !b.getOwnerId().equals(old.getOwnerId()) || !Objects.equals(old.getCompanyId(), c.companyId())) {
                throw FleetAccess.bad("replacesId", "The document being renewed wasn't found for this owner.");
            }
            if (old.getReplacedById() != null) throw FleetAccess.conflict("That document has already been renewed.");
        }
        long now = System.currentTimeMillis();
        FleetDocument d = mongo.insert(FleetDocument.builder()
                .companyId(c.companyId())
                .officeId(officeId)
                .ownerType(b.getOwnerType())
                .ownerId(b.getOwnerId())
                .ownerName(ownerName)
                .docType(b.getDocType())
                .number(b.getNumber())
                .issuedOn(b.getIssuedOn())
                .expiresOn(b.getExpiresOn())
                .fileUrl(b.getFileUrl())
                .verifiedById(c.id())
                .verifiedByName(c.name())
                .verifiedAt(now)
                .build());
        if (old != null) {
            old.setReplacedById(d.getId());
            mongo.save(old);
        }
        if (vehicle != null) {
            events.add(vehicle, EventKind.DOCUMENT, FleetRules.label(b.getDocType()) + (old != null ? " renewed" : " added")
                    + (b.getExpiresOn() != null ? ", expires " + shortly.mandmcorp.dev.shortly.utils.BusinessDay.of(b.getExpiresOn()) : ""), c.id(), c.name());
        }
        return d;
    }

    // =================== Transfers ===================

    public List<VehicleTransfer> transfers(String status, String officeId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.orOperator(Criteria.where("fromOfficeId").is(office), Criteria.where("toOfficeId").is(office));
        if (!FleetAccess.blank(status)) cr.and("status").is(DefectService.parse(TransferStatus.class, status, "status"));
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "sentAt")).limit(500), VehicleTransfer.class);
    }

    public VehicleTransfer send(FleetRequests.TransferBody b) {
        FleetAccess.Caller c = access.staff();
        if (b == null || FleetAccess.blank(b.getVehicleId())) throw FleetAccess.bad("vehicleId", "Choose the vehicle.");
        Vehicle v = core.vehicle(c, b.getVehicleId());
        Map<String, String> errors = new LinkedHashMap<>();
        if (FleetAccess.blank(b.getToOfficeId())) errors.put("toOfficeId", "Choose the receiving station.");
        else if (b.getToOfficeId().equals(v.getOfficeId())) errors.put("toOfficeId", "The vehicle is already at this station.");
        if (FleetAccess.blank(b.getReason())) errors.put("reason", "Give a reason for the transfer.");
        if (b.getOdometerKm() == null) errors.put("odometerKm", "Enter the odometer reading.");
        else if (b.getOdometerKm() < core.odometer(v)) errors.put("odometerKm", "The odometer can't be lower than the last reading (" + Math.round(core.odometer(v)) + " km).");
        if (b.getFuelLevel() == null) errors.put("fuelLevel", "Choose the fuel level.");
        if (!errors.isEmpty()) throw new FieldValidationException(errors);
        Office to = core.office(b.getToOfficeId());
        if (to == null || !Objects.equals(to.getCompanyId(), c.companyId())) throw FleetAccess.bad("toOfficeId", "Station not found.");
        if (core.openCheckoutForVehicle(v.getId()) != null) throw FleetAccess.conflict("Check the vehicle in before transferring it.");
        if (v.getStatus() == VehicleStatus.IN_TRANSIT || v.getStatus() == VehicleStatus.PENDING_DISPOSAL || v.getStatus() == VehicleStatus.DISPOSED) {
            throw FleetAccess.conflict("The vehicle is " + FleetRules.label(v.getStatus()) + " and can't be transferred.");
        }
        VehicleTransfer t = mongo.insert(VehicleTransfer.builder()
                .companyId(c.companyId())
                .vehicleId(v.getId())
                .assetId(v.getAssetId())
                .fromOfficeId(v.getOfficeId())
                .fromOfficeName(v.getOfficeName())
                .toOfficeId(to.getId())
                .toOfficeName(to.getName())
                .reason(b.getReason().trim())
                .transporterName(b.getTransporterName())
                .odometerKm(b.getOdometerKm())
                .fuelLevel(b.getFuelLevel())
                .condition(b.getCondition())
                .accessories(b.getAccessories())
                .status(TransferStatus.IN_TRANSIT)
                .previousStatus(v.getStatus())
                .previousStatusReason(v.getStatusReason())
                .sentAt(System.currentTimeMillis())
                .sentById(c.id())
                .sentByName(c.name())
                .build());
        core.raiseOdometer(v, b.getOdometerKm());
        core.setStatus(v, VehicleStatus.IN_TRANSIT, "Transfer to " + to.getName(), c.id(), c.name());
        events.add(v, EventKind.TRANSFER, "Sent to " + to.getName() + ": " + t.getReason(), c.id(), c.name());
        return t;
    }

    public VehicleTransfer receive(String id, FleetRequests.ReceiveBody b) {
        FleetAccess.Caller c = access.staff();
        VehicleTransfer t = id == null ? null : mongo.findById(id, VehicleTransfer.class);
        if (t == null || !Objects.equals(t.getCompanyId(), c.companyId())
                || (c.isManager() && !c.officeId().equals(t.getToOfficeId()) && !c.officeId().equals(t.getFromOfficeId()))) {
            throw FleetAccess.notFound("Transfer not found");
        }
        if (c.isManager() && !c.officeId().equals(t.getToOfficeId())) {
            throw FleetAccess.forbidden("Only " + t.getToOfficeName() + " can sign for this vehicle.");
        }
        if (t.getStatus() != TransferStatus.IN_TRANSIT) throw FleetAccess.conflict("This transfer is already " + FleetRules.label(t.getStatus()) + ".");
        if (b == null || b.getAccept() == null) throw FleetAccess.bad("accept", "Accept or reject the vehicle.");
        Vehicle v = core.vehicleById(t.getVehicleId());
        if (v == null) throw FleetAccess.notFound("Vehicle not found");
        if (b.getOdometerKm() != null && b.getOdometerKm() < core.odometer(v)) {
            throw FleetAccess.bad("odometerKm", "The odometer can't be lower than the reading when sent (" + Math.round(core.odometer(v)) + " km).");
        }
        long now = System.currentTimeMillis();
        t.setReceivedAt(now);
        t.setReceivedById(c.id());
        t.setReceivedByName(c.name());
        t.setReceivedOdometerKm(b.getOdometerKm());
        t.setReceiveNote(b.getNote());
        t.setDiscrepancy(FleetAccess.blank(b.getDiscrepancy()) ? null : b.getDiscrepancy().trim());
        t.setStatus(b.getAccept() ? TransferStatus.RECEIVED : TransferStatus.REJECTED);
        mongo.save(t);
        core.raiseOdometer(v, b.getOdometerKm());
        if (b.getAccept()) {
            v.setOfficeId(t.getToOfficeId());
            v.setOfficeName(t.getToOfficeName());
            // The usual rider worked at the old station.
            v.setDefaultRiderId(null);
            v.setDefaultRiderName(null);
            core.save(v);
            mongo.updateMulti(new Query(Criteria.where("ownerType").is(OwnerType.VEHICLE).and("ownerId").is(v.getId())),
                    new org.springframework.data.mongodb.core.query.Update().set("officeId", t.getToOfficeId()), FleetDocument.class);
            events.add(v, EventKind.TRANSFER, "Received at " + t.getToOfficeName()
                    + (FleetAccess.blank(b.getNote()) ? "" : ": " + b.getNote()), c.id(), c.name());
            String block = core.blockReason(v);
            core.setStatus(v, block == null ? VehicleStatus.ACTIVE : VehicleStatus.OUT_OF_SERVICE,
                    block == null ? "Received from " + t.getFromOfficeName() : block, c.id(), c.name());
        } else {
            events.add(v, EventKind.TRANSFER, "Rejected by " + t.getToOfficeName()
                    + (FleetAccess.blank(b.getNote()) ? "" : ": " + b.getNote()), c.id(), c.name());
            VehicleStatus back = t.getPreviousStatus() != null ? t.getPreviousStatus() : VehicleStatus.ACTIVE;
            core.setStatus(v, back, t.getPreviousStatusReason() != null ? t.getPreviousStatusReason() : "Transfer rejected", c.id(), c.name());
        }
        if (t.getDiscrepancy() != null) {
            defects.create(v, DefectSource.MANAGER, DefectCategory.BODY, Severity.MEDIUM,
                    "Transfer discrepancy: " + t.getDiscrepancy(), null, null, c.id(), c.name(), null, null);
        }
        return t;
    }

    // =================== Disposal ===================

    public VehicleDisposal requestDisposal(String vehicleId, FleetRequests.DisposalBody b) {
        FleetAccess.Caller c = access.staff();
        Vehicle v = core.vehicle(c, vehicleId);
        if (b == null || b.getReason() == null) throw FleetAccess.bad("reason", "Choose the reason for disposal.");
        if (b.getMethod() == null) throw FleetAccess.bad("method", "Choose how the vehicle is disposed of.");
        if (core.openCheckoutForVehicle(v.getId()) != null) throw FleetAccess.conflict("Check the vehicle in before disposing of it.");
        if (v.getStatus() == VehicleStatus.PENDING_DISPOSAL || v.getStatus() == VehicleStatus.DISPOSED || v.getStatus() == VehicleStatus.IN_TRANSIT) {
            throw FleetAccess.conflict("The vehicle is " + FleetRules.label(v.getStatus()) + ".");
        }
        VehicleDisposal d = mongo.insert(VehicleDisposal.builder()
                .companyId(c.companyId())
                .vehicleId(v.getId())
                .officeId(v.getOfficeId())
                .reason(b.getReason())
                .method(b.getMethod())
                .proceeds(b.getProceeds())
                .buyer(b.getBuyer())
                .notes(b.getNotes())
                .brandingRemoved(b.isBrandingRemoved())
                .trackerRemoved(b.isTrackerRemoved())
                .documentsRetained(b.isDocumentsRetained())
                .evidenceUrl(b.getEvidenceUrl())
                .status(DisposalStatus.PENDING_APPROVAL)
                .requestedById(c.id())
                .requestedByName(c.name())
                .requestedAt(System.currentTimeMillis())
                .build());
        core.setStatus(v, VehicleStatus.PENDING_DISPOSAL, "Disposal requested: " + FleetRules.label(b.getReason()), c.id(), c.name());
        events.add(v, EventKind.DISPOSAL, "Disposal requested (" + FleetRules.label(b.getMethod()) + ")", c.id(), c.name());
        return d;
    }

    public VehicleDisposal decideDisposal(String vehicleId, FleetRequests.DecisionBody b) {
        FleetAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only an admin can approve or reject a disposal.");
        Vehicle v = core.vehicle(c, vehicleId);
        VehicleDisposal d = mongo.findOne(new Query(Criteria.where("vehicleId").is(vehicleId).and("status").is(DisposalStatus.PENDING_APPROVAL)), VehicleDisposal.class);
        if (d == null) throw FleetAccess.conflict("There is no disposal waiting for a decision on this vehicle.");
        if (b == null || b.getApprove() == null) throw FleetAccess.bad("approve", "Approve or reject the disposal.");
        String note = b.getNote() != null ? b.getNote() : b.getReason();
        d.setStatus(b.getApprove() ? DisposalStatus.APPROVED : DisposalStatus.REJECTED);
        d.setApprovedByName(c.name());
        d.setApprovedAt(System.currentTimeMillis());
        d.setDecisionNote(note);
        mongo.save(d);
        if (b.getApprove()) {
            v.setCurrentRiderId(null);
            v.setCurrentRiderName(null);
            v.setDefaultRiderId(null);
            v.setDefaultRiderName(null);
            core.setStatus(v, VehicleStatus.DISPOSED, "Disposed (" + FleetRules.label(d.getMethod()) + ")", c.id(), c.name());
        } else {
            core.setStatus(v, VehicleStatus.OUT_OF_SERVICE, "Disposal rejected" + (FleetAccess.blank(note) ? "" : ": " + note), c.id(), c.name());
        }
        events.add(v, EventKind.DISPOSAL, "Disposal " + (b.getApprove() ? "approved" : "rejected") + (FleetAccess.blank(note) ? "" : ": " + note), c.id(), c.name());
        return d;
    }
}
