package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetDocument;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.CheckoutStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;

/** Part I: the rider app's "My bike" screen. */
@Service
@RequiredArgsConstructor
public class RiderFleetService {

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetSettingsService settings;
    private final InspectionService inspections;

    public record RiderRef(String id, String name) {}
    public record LicenceView(String id, String number, Long expiresOn, String fileUrl) {}

    public record Today(RiderRef rider, Vehicle vehicle, List<Vehicle> available, Double lastOdometerKm,
                        Inspection inspection, VehicleCheckout checkout, LicenceView licence,
                        List<Defect> openDefects, Map<String, Object> settings) {}

    public Today today() {
        FleetAccess.Caller c = access.caller();
        if (!c.isRider()) throw FleetAccess.forbidden("This screen is for riders.");
        Vehicle vehicle = core.riderVehicle(c.id(), c.companyId());
        if (vehicle != null) core.withDocs(vehicle);

        List<Vehicle> available = List.of();
        if (c.officeId() != null) {
            List<Vehicle> station = mongo.find(new Query(FleetAccess.companyCriteria(c).and("officeId").is(c.officeId())
                    .and("status").in(VehicleStatus.ACTIVE, VehicleStatus.RESTRICTED)).with(Sort.by("assetId")), Vehicle.class);
            List<String> out = mongo.find(new Query(Criteria.where("vehicleId").in(station.stream().map(Vehicle::getId).toList())
                    .and("status").is(CheckoutStatus.OUT)), VehicleCheckout.class).stream().map(VehicleCheckout::getVehicleId).toList();
            available = core.withDocs(station.stream().filter(v -> !out.contains(v.getId())).toList());
        }

        List<Defect> open = vehicle == null ? List.of() : mongo.find(new Query(Criteria.where("vehicleId").is(vehicle.getId())
                .and("status").ne(DefectStatus.CLOSED)).with(Sort.by(Sort.Direction.DESC, "reportedAt")), Defect.class);
        FleetDocument licence = core.currentLicence(c.id());
        FleetSettings s = settings.forCompany(c.companyId());
        return new Today(new RiderRef(c.id(), c.name()), vehicle, available,
                vehicle == null ? null : vehicle.getOdometerKm(),
                inspections.todaysInspection(c.id()),
                core.openCheckoutForRider(c.id()),
                licence == null ? null : new LicenceView(licence.getId(), licence.getNumber(), licence.getExpiresOn(), licence.getFileUrl()),
                open,
                Map.of("inspectionPolicy", s.getInspectionPolicy(), "expiryReminderDays", s.getExpiryReminderDays()));
    }
}
