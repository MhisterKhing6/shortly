package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.FuelRequest;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FuelEntry;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;

/** Part G: fuel fill-ups per vehicle. */
@Service
@RequiredArgsConstructor
public class FuelService {

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetEventService events;

    public List<FuelEntry> list(String vehicleId, Long from, Long to, String officeId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!FleetAccess.blank(vehicleId)) cr.and("vehicleId").is(vehicleId);
        if (from != null || to != null) {
            Criteria at = Criteria.where("at");
            if (from != null) at.gte(from);
            if (to != null) at.lt(to);
            cr.andOperator(at);
        }
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "at")).limit(1000), FuelEntry.class);
    }

    public FuelEntry add(FleetRequests.FuelBody b) {
        FleetAccess.Caller c = access.staff();
        if (b == null || FleetAccess.blank(b.getVehicleId())) throw FleetAccess.bad("vehicleId", "Choose the vehicle.");
        Vehicle v = core.vehicle(c, b.getVehicleId());
        FuelRequest request = null;
        if (!FleetAccess.blank(b.getFuelRequestId())) {
            request = mongo.findById(b.getFuelRequestId(), FuelRequest.class);
            if (request == null || (request.getOfficeId() != null && !access.canSee(c, c.companyId(), request.getOfficeId()))) {
                throw FleetAccess.bad("fuelRequestId", "Fuel request not found.");
            }
        }
        User rider = null;
        if (!FleetAccess.blank(b.getRiderId())) rider = core.rider(c, b.getRiderId());
        else if (request != null && request.getRiderInfo() != null && request.getRiderInfo().getRiderId() != null) {
            rider = core.rider(c, request.getRiderInfo().getRiderId());
        }
        return record(c.id(), c.name(), v, rider, b, request);
    }

    /** Validates and stores a fill-up; also used when a paid fuel request carries the vehicle details. */
    public FuelEntry record(String byId, String byName, Vehicle v, User rider, FleetRequests.FuelBody b, FuelRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (b.getLitres() == null || b.getLitres() <= 0) errors.put("litres", "Enter the litres (more than 0).");
        if (b.getAmount() == null || b.getAmount() <= 0) errors.put("amount", "Enter the amount paid (more than 0).");
        if (b.getOdometerKm() == null) {
            errors.put("odometerKm", "Enter the odometer reading.");
        } else {
            FuelEntry last = mongo.findOne(new Query(Criteria.where("vehicleId").is(v.getId())).with(Sort.by(Sort.Direction.DESC, "odometerKm")), FuelEntry.class);
            if (last != null && last.getOdometerKm() != null && b.getOdometerKm() < last.getOdometerKm()) {
                errors.put("odometerKm", "The odometer can't be lower than at the last fill-up (" + Math.round(last.getOdometerKm()) + " km).");
            }
        }
        if (!errors.isEmpty()) throw new FieldValidationException(errors);
        if (request != null && mongo.exists(new Query(Criteria.where("fuelRequestId").is(request.getId())), FuelEntry.class)) {
            throw FleetAccess.conflict("A fill-up is already recorded for this fuel request.");
        }
        FuelEntry e = mongo.insert(FuelEntry.builder()
                .companyId(v.getCompanyId())
                .vehicleId(v.getId())
                .assetId(v.getAssetId())
                .officeId(v.getOfficeId())
                .riderId(rider == null ? null : rider.getUserId())
                .riderName(rider == null ? null : rider.getName())
                .at(b.getAt() != null ? b.getAt() : System.currentTimeMillis())
                .litres(b.getLitres())
                .amount(b.getAmount())
                .odometerKm(b.getOdometerKm())
                .station(b.getStation())
                .paymentMethod(b.getPaymentMethod())
                .receiptUrl(b.getReceiptUrl())
                .fullTank(b.getFullTank())
                .fuelRequestId(request == null ? null : request.getId())
                .createdById(byId)
                .createdByName(byName)
                .build());
        core.raiseOdometer(v, b.getOdometerKm());
        core.save(v);
        events.add(v, EventKind.FUEL, String.format("Fuel %.1f l, GHS %.2f at %d km", b.getLitres(), b.getAmount(), Math.round(b.getOdometerKm())), byId, byName);
        return e;
    }

    /** Fill-up from a paid fuel request that carries vehicleId, odometerKm and litres. */
    public FuelEntry recordForRequest(FuelRequest request) {
        FleetAccess.Caller c = access.staff();
        Vehicle v = core.vehicle(c, request.getVehicleId());
        User rider = null;
        if (request.getRiderInfo() != null && request.getRiderInfo().getRiderId() != null) {
            rider = core.rider(c, request.getRiderInfo().getRiderId());
        }
        FleetRequests.FuelBody b = new FleetRequests.FuelBody();
        b.setVehicleId(v.getId());
        b.setLitres(request.getLitres());
        b.setAmount(request.getAmount());
        b.setOdometerKm(request.getOdometerKm());
        b.setStation(request.getStation());
        b.setReceiptUrl(request.getReceiptUrl());
        return record(c.id(), c.name(), v, rider, b, request);
    }
}
