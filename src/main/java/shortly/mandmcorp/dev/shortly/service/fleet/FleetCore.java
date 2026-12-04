package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.enums.UserStatusEnum;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetDocument;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.CheckoutStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectDisposition;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.OwnerType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;
import shortly.mandmcorp.dev.shortly.repository.OfficeRepository;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;

/** Shared fleet operations used by the vehicle, inspection, defect, incident, fuel and report services. */
@Service
@RequiredArgsConstructor
public class FleetCore {

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetEventService events;
    private final OfficeRepository officeRepository;
    private final UserRepository userRepository;

    // ---- Vehicles ----
    public Vehicle vehicleById(String id) {
        return id == null ? null : mongo.findById(id, Vehicle.class);
    }

    /** Vehicle visible to the caller (riders: one of their station), with docsBlocking filled. 404 otherwise. */
    public Vehicle vehicle(FleetAccess.Caller c, String id) {
        Vehicle v = vehicleById(id);
        if (v == null || !access.canSee(c, v.getCompanyId(), v.getOfficeId())) throw FleetAccess.notFound("Vehicle not found");
        return withDocs(v);
    }

    public Vehicle withDocs(Vehicle v) {
        if (v != null) v.setDocsBlocking(docsBlocking(List.of(v)).getOrDefault(v.getId(), List.of()));
        return v;
    }

    public List<Vehicle> withDocs(List<Vehicle> vs) {
        Map<String, List<DocType>> blocking = docsBlocking(vs);
        vs.forEach(v -> v.setDocsBlocking(blocking.getOrDefault(v.getId(), List.of())));
        return vs;
    }

    /** Required vehicle documents that are expired or missing, per vehicle id. */
    public Map<String, List<DocType>> docsBlocking(List<Vehicle> vehicles) {
        Map<String, List<DocType>> out = new HashMap<>();
        if (vehicles.isEmpty()) return out;
        List<String> ids = vehicles.stream().map(Vehicle::getId).toList();
        List<FleetDocument> docs = mongo.find(new Query(Criteria.where("ownerType").is(OwnerType.VEHICLE)
                .and("ownerId").in(ids).and("replacedById").is(null)
                .and("docType").in(FleetRules.REQUIRED_VEHICLE_DOCS)), FleetDocument.class);
        Map<String, Map<DocType, Long>> expiry = new HashMap<>();
        Map<String, Set<DocType>> present = new HashMap<>();
        for (FleetDocument d : docs) {
            present.computeIfAbsent(d.getOwnerId(), k -> EnumSet.noneOf(DocType.class)).add(d.getDocType());
            Map<DocType, Long> m = expiry.computeIfAbsent(d.getOwnerId(), k -> new EnumMap<>(DocType.class));
            // If two current docs of one type exist, the later expiry counts (null = never expires).
            Long prev = m.get(d.getDocType());
            boolean had = m.containsKey(d.getDocType());
            if (!had || (prev != null && (d.getExpiresOn() == null || d.getExpiresOn() > prev))) m.put(d.getDocType(), d.getExpiresOn());
        }
        long now = System.currentTimeMillis();
        for (Vehicle v : vehicles) {
            out.put(v.getId(), FleetRules.docsBlocking(expiry.getOrDefault(v.getId(), Map.of()),
                    present.getOrDefault(v.getId(), Set.of()), now));
        }
        return out;
    }

    public Vehicle save(Vehicle v) {
        v.setUpdatedAt(System.currentTimeMillis());
        List<DocType> blocking = v.getDocsBlocking();
        Vehicle saved = mongo.save(v);
        saved.setDocsBlocking(blocking);
        return saved;
    }

    /** Changes the status, saves, and writes a STATUS event. */
    public void setStatus(Vehicle v, VehicleStatus status, String reason, String byId, String byName) {
        VehicleStatus from = v.getStatus();
        v.setStatus(status);
        v.setStatusReason(reason);
        save(v);
        events.add(v, EventKind.STATUS, FleetRules.label(from) + " → " + FleetRules.label(status)
                + (reason != null && !reason.isBlank() ? ": " + reason : ""), byId, byName, status);
    }

    /** Takes an ACTIVE or RESTRICTED vehicle off the road; other statuses are left as they are. */
    public boolean takeOffRoad(Vehicle v, String reason, String byId, String byName) {
        if (v.getStatus() == VehicleStatus.ACTIVE || v.getStatus() == VehicleStatus.RESTRICTED) {
            setStatus(v, VehicleStatus.OUT_OF_SERVICE, reason, byId, byName);
            return true;
        }
        return false;
    }

    /** Raises the odometer (it never goes down). Does not save. */
    public void raiseOdometer(Vehicle v, Double km) {
        if (km != null && (v.getOdometerKm() == null || km > v.getOdometerKm())) v.setOdometerKm(km);
    }

    public double odometer(Vehicle v) {
        return v.getOdometerKm() == null ? 0 : v.getOdometerKm();
    }

    /** Status after a repair or transfer: ACTIVE unless a REMOVE_FROM_SERVICE defect is open or documents block. */
    public String blockReason(Vehicle v) {
        withDocs(v);
        if (hasOpenRemoveFromServiceDefect(v.getId())) return "A defect that removes it from service is still open";
        if (!v.getDocsBlocking().isEmpty()) return "Documents expired or missing";
        return null;
    }

    public boolean hasOpenRemoveFromServiceDefect(String vehicleId) {
        return mongo.exists(new Query(Criteria.where("vehicleId").is(vehicleId)
                .and("disposition").is(DefectDisposition.REMOVE_FROM_SERVICE)
                .and("status").ne(DefectStatus.CLOSED)), Defect.class);
    }

    // ---- Check-outs ----
    public VehicleCheckout openCheckoutForVehicle(String vehicleId) {
        return mongo.findOne(new Query(Criteria.where("vehicleId").is(vehicleId).and("status").is(CheckoutStatus.OUT)), VehicleCheckout.class);
    }

    public VehicleCheckout openCheckoutForRider(String riderId) {
        return mongo.findOne(new Query(Criteria.where("riderId").is(riderId).and("status").is(CheckoutStatus.OUT)), VehicleCheckout.class);
    }

    // ---- Offices and riders ----
    public Office office(String officeId) {
        return officeId == null ? null : officeRepository.findById(officeId).orElse(null);
    }

    public String officeName(String officeId) {
        Office o = office(officeId);
        return o == null ? null : o.getName();
    }

    /** A rider of the caller's company, visible to the caller (managers: their station). 404 otherwise. */
    public User rider(FleetAccess.Caller c, String riderId) {
        User u = riderId == null ? null : userRepository.findById(riderId).orElse(null);
        if (u == null || u.getRole() != UserRole.RIDER || !Objects.equals(u.getCompanyId(), c.companyId())) {
            throw FleetAccess.notFound("Rider not found");
        }
        if (c.isManager() && (u.getOfficeIds() == null || !u.getOfficeIds().contains(c.officeId()))) {
            throw FleetAccess.notFound("Rider not found");
        }
        return u;
    }

    public static String riderOffice(User u) {
        return u.getOfficeIds() != null && !u.getOfficeIds().isEmpty() ? u.getOfficeIds().get(0) : u.getOfficeId();
    }

    /** Active riders of a station (or all stations of the company when officeId is null). */
    public List<User> activeRiders(String companyId, String officeId) {
        List<User> riders = officeId == null
                ? userRepository.findByRoleAndCompanyId(UserRole.RIDER, companyId)
                : userRepository.findByRoleAndOfficeIdsContaining(UserRole.RIDER, officeId);
        List<User> out = new ArrayList<>();
        for (User r : riders) {
            if (Objects.equals(r.getCompanyId(), companyId) && r.getStatus() == UserStatusEnum.ACTIVE) out.add(r);
        }
        return out;
    }

    public List<User> managersOf(String officeId) {
        return officeId == null ? List.of() : userRepository.findByRoleAndOfficeIdsContaining(UserRole.MANAGER, officeId);
    }

    public List<User> admins(String companyId) {
        List<User> out = new ArrayList<>(userRepository.findByRoleAndCompanyId(UserRole.ADMIN, companyId));
        out.addAll(userRepository.findByRoleAndCompanyId(UserRole.SUPERADMIN, companyId));
        return out;
    }

    /** The rider's current (not replaced) driving licence with the latest expiry, or null. */
    public FleetDocument currentLicence(String riderId) {
        List<FleetDocument> docs = mongo.find(new Query(Criteria.where("ownerType").is(OwnerType.RIDER)
                .and("ownerId").is(riderId).and("docType").is(DocType.DRIVING_LICENCE).and("replacedById").is(null))
                .with(Sort.by(Sort.Direction.DESC, "verifiedAt")), FleetDocument.class);
        FleetDocument best = null;
        for (FleetDocument d : docs) {
            if (best == null) { best = d; continue; }
            if (best.getExpiresOn() != null && (d.getExpiresOn() == null || d.getExpiresOn() > best.getExpiresOn())) best = d;
        }
        return best;
    }

    /** The vehicle a rider is using: the one checked out to them, else their usual one. */
    public Vehicle riderVehicle(String riderId, String companyId) {
        VehicleCheckout open = openCheckoutForRider(riderId);
        if (open != null) return vehicleById(open.getVehicleId());
        return mongo.findOne(new Query(Criteria.where("companyId").is(companyId).and("defaultRiderId").is(riderId)
                .and("status").ne(VehicleStatus.DISPOSED)), Vehicle.class);
    }
}
