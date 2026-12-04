package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.CheckoutStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectSource;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.IncidentType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.WorkOrderKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.WorkOrderStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.FuelEntry;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderObservation;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleEvent;
import shortly.mandmcorp.dev.shortly.model.fleet.WorkOrder;
import shortly.mandmcorp.dev.shortly.utils.BusinessDay;

/** Part H: fleet dashboard, rider performance (raw counts) and the coaching log. */
@Service
@RequiredArgsConstructor
public class FleetReportService {

    public static final Set<String> SERIOUS_HABITS = Set.of("SPEEDING", "PHONE_WHILE_MOVING", "UNSAFE_OVERTAKING", "NO_PPE",
            "IGNORING_DEFECTS", "UNREPORTED_DAMAGE", "UNAUTHORISED_USE", "TRACKER_TAMPERING");
    public static final Set<String> MINOR_HABITS = Set.of("OVERLOADING", "BOX_UNSECURED");

    private static final long HOUR_MS = 3_600_000L;

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetEventService events;
    private final FleetSettingsService settings;

    public record Kpi(long activeVehicles, long availableVehicles, long requiredInspections, long completedInspections,
                      long servicesScheduled, long servicesOnTime, long breakdowns, long accidents, double distanceKm,
                      double maintenanceCost, double fuelCost, double downtimeHours, long vehicleDaysUsed,
                      long vehicleDaysAvailable, long defectsRepaired, long repeatDefects) {}

    public record VehicleRow(String vehicleId, String assetId, String officeName, Double purchasePrice, double distanceKm,
                             double fuelCost, double maintenanceCost, double repairCost12m, long breakdowns90d,
                             long repeatDefects, double downtimeHours, long daysUsed) {}

    public record Dashboard(long from, long to, Kpi kpi, List<VehicleRow> vehicles) {}

    public record RiderPerformance(String riderId, String riderName, long assigned, long delivered, Long onTime,
                                   double cashExpected, double cashShort, Long complaints, long accidents, long nearMisses,
                                   long seriousHabits, long minorHabits, long workingDays, long inspectionsDone,
                                   long defectsReported, long defectsHidden, long fuelFlags, long fuelFills,
                                   Long shiftsLate, Long shifts) {}

    // =================== Dashboard ===================

    public Dashboard dashboard(Long fromMs, Long toMs, String officeId) {
        FleetAccess.Caller c = access.staff();
        long[] range = range(fromMs, toMs);
        long from = range[0], to = range[1], now = System.currentTimeMillis();
        String office = access.officeFilter(c, officeId);
        FleetSettings s = settings.forCompany(c.companyId());

        Criteria vc = FleetAccess.companyCriteria(c).and("status").ne(VehicleStatus.DISPOSED);
        if (office != null) vc.and("officeId").is(office);
        List<Vehicle> vehicles = mongo.find(new Query(vc), Vehicle.class);
        List<String> ids = vehicles.stream().map(Vehicle::getId).toList();

        List<VehicleCheckout> checkouts = byVehicles(ids, "outAt", from, to, VehicleCheckout.class);
        List<FuelEntry> fuel = byVehicles(ids, "at", from, to, FuelEntry.class);
        List<Incident> incidents = byVehicles(ids, "at", from, to, Incident.class);
        List<WorkOrder> verified = mongo.find(new Query(Criteria.where("vehicleId").in(ids).and("status").is(WorkOrderStatus.VERIFIED)
                .and("verifiedAt").gte(from).lt(to)), WorkOrder.class);
        List<WorkOrder> verified12m = mongo.find(new Query(Criteria.where("vehicleId").in(ids).and("status").is(WorkOrderStatus.VERIFIED)
                .and("verifiedAt").gte(now - 365 * FleetRules.DAY_MS)), WorkOrder.class);
        List<Incident> breakdowns90 = mongo.find(new Query(Criteria.where("vehicleId").in(ids).and("type").is(IncidentType.BREAKDOWN)
                .and("at").gte(now - 90 * FleetRules.DAY_MS)), Incident.class);
        List<Defect> closed = mongo.find(new Query(Criteria.where("vehicleId").in(ids).and("status").is(DefectStatus.CLOSED)
                .and("closedAt").gte(from).lt(to)), Defect.class);
        Map<String, Double> downtime = downtimeHours(vehicles, from, Math.min(to, now));

        // Inspections before check-out: one required per rider-day with a check-out.
        Map<String, Long> firstOut = new HashMap<>();
        for (VehicleCheckout co : checkouts) firstOut.merge(co.getRiderId() + "|" + co.getDate(), co.getOutAt(), Math::min);
        long completedInspections = 0;
        if (!firstOut.isEmpty()) {
            Set<String> riders = new HashSet<>();
            firstOut.keySet().forEach(k -> riders.add(k.substring(0, k.indexOf('|'))));
            List<Inspection> insp = mongo.find(new Query(Criteria.where("riderId").in(riders).and("at").gte(from - FleetRules.DAY_MS).lt(to)), Inspection.class);
            Set<String> done = new HashSet<>();
            for (Inspection i : insp) {
                Long out = firstOut.get(i.getRiderId() + "|" + i.getDate());
                if (out != null && i.getAt() <= out) done.add(i.getRiderId() + "|" + i.getDate());
            }
            completedInspections = done.size();
        }

        // Services: preventive work orders verified in the period, plus vehicles that fell due in it and weren't serviced.
        long scheduled = 0, onTime = 0;
        Set<String> servicedVehicles = new HashSet<>();
        for (WorkOrder wo : verified) {
            if (wo.getKind() != WorkOrderKind.PREVENTIVE) continue;
            scheduled++;
            servicedVehicles.add(wo.getVehicleId());
            if (onTime(wo, vehicleById(vehicles, wo.getVehicleId()), s)) onTime++;
        }
        for (Vehicle v : vehicles) {
            if (servicedVehicles.contains(v.getId())) continue;
            Long dueAt = DefectService.serviceDueAt(v, s);
            Double dueKm = DefectService.serviceDueKm(v, s);
            boolean dueByDate = dueAt != null && dueAt >= from && dueAt < to;
            boolean dueByKm = dueKm != null && core.odometer(v) >= dueKm && (dueAt == null || dueAt >= from);
            if (dueByDate || dueByKm) scheduled++;
        }

        Map<String, VehicleAgg> agg = new HashMap<>();
        vehicles.forEach(v -> agg.put(v.getId(), new VehicleAgg()));
        Set<String> vehicleDays = new HashSet<>();
        double distance = 0;
        for (VehicleCheckout co : checkouts) {
            vehicleDays.add(co.getVehicleId() + "|" + co.getDate());
            agg.get(co.getVehicleId()).days.add(co.getDate());
            if (co.getStatus() == CheckoutStatus.RETURNED && co.getInOdometerKm() != null && co.getOutOdometerKm() != null) {
                double d = Math.max(0, co.getInOdometerKm() - co.getOutOdometerKm());
                distance += d;
                agg.get(co.getVehicleId()).distance += d;
            }
        }
        double fuelCost = 0;
        for (FuelEntry f : fuel) {
            fuelCost += nz(f.getAmount());
            agg.get(f.getVehicleId()).fuel += nz(f.getAmount());
        }
        double maintenance = 0;
        for (WorkOrder wo : verified) {
            maintenance += nz(wo.getTotalCost());
            agg.get(wo.getVehicleId()).maintenance += nz(wo.getTotalCost());
        }
        for (WorkOrder wo : verified12m) agg.get(wo.getVehicleId()).repair12m += nz(wo.getTotalCost());
        for (Incident i : breakdowns90) agg.get(i.getVehicleId()).breakdowns90++;
        long repeats = 0;
        for (Defect d : closed) {
            if (d.getRepeatOfId() != null) {
                repeats++;
                agg.get(d.getVehicleId()).repeats++;
            }
        }
        long breakdowns = incidents.stream().filter(i -> i.getType() == IncidentType.BREAKDOWN).count();
        long accidents = incidents.stream().filter(i -> i.getType() == IncidentType.ACCIDENT).count();
        long days = Math.max(1, (long) Math.ceil((to - from) / (double) FleetRules.DAY_MS));

        Kpi kpi = new Kpi(vehicles.size(),
                vehicles.stream().filter(v -> v.getStatus() == VehicleStatus.ACTIVE || v.getStatus() == VehicleStatus.RESTRICTED).count(),
                firstOut.size(), completedInspections, scheduled, onTime, breakdowns, accidents, round(distance),
                round(maintenance), round(fuelCost), round(downtime.values().stream().mapToDouble(Double::doubleValue).sum()),
                vehicleDays.size(), vehicles.size() * days, closed.size(), repeats);

        List<VehicleRow> rows = new ArrayList<>();
        for (Vehicle v : vehicles) {
            VehicleAgg a = agg.get(v.getId());
            rows.add(new VehicleRow(v.getId(), v.getAssetId(), v.getOfficeName(), v.getPurchasePrice(), round(a.distance),
                    round(a.fuel), round(a.maintenance), round(a.repair12m), a.breakdowns90, a.repeats,
                    round(downtime.getOrDefault(v.getId(), 0.0)), a.days.size()));
        }
        rows.sort((x, y) -> String.valueOf(x.assetId()).compareTo(String.valueOf(y.assetId())));
        return new Dashboard(from, to, kpi, rows);
    }

    private static final class VehicleAgg {
        double distance, fuel, maintenance, repair12m;
        long breakdowns90, repeats;
        Set<String> days = new HashSet<>();
    }

    /** Done within 7 days of the due date, or within 10% of the km interval of the due km. */
    private boolean onTime(WorkOrder wo, Vehicle v, FleetSettings s) {
        long doneAt = wo.getVerifiedAt() != null ? wo.getVerifiedAt() : wo.getCreatedAt();
        if (wo.getServiceDueAt() != null && Math.abs(doneAt - wo.getServiceDueAt()) <= 7 * FleetRules.DAY_MS) return true;
        if (wo.getServiceDueKm() != null && wo.getOdometerKm() != null) {
            int interval = v != null && v.getServiceIntervalKm() != null ? v.getServiceIntervalKm() : s.getDefaultServiceIntervalKm();
            return Math.abs(wo.getOdometerKm() - wo.getServiceDueKm()) <= interval * 0.10;
        }
        return false;
    }

    /** Hours each vehicle spent OUT_OF_SERVICE or IN_REPAIR within [from, to), from its STATUS events. */
    private Map<String, Double> downtimeHours(List<Vehicle> vehicles, long from, long to) {
        Map<String, Double> out = new HashMap<>();
        if (vehicles.isEmpty() || to <= from) return out;
        Map<String, List<VehicleEvent>> byVehicle = new HashMap<>();
        for (VehicleEvent e : events.statusEvents(vehicles.stream().map(Vehicle::getId).toList(), to)) {
            byVehicle.computeIfAbsent(e.getVehicleId(), k -> new ArrayList<>()).add(e);
        }
        for (Vehicle v : vehicles) {
            VehicleStatus status = null;
            long since = from;
            double hours = 0;
            for (VehicleEvent e : byVehicle.getOrDefault(v.getId(), List.of())) {
                if (e.getAt() > from && isDown(status)) hours += (e.getAt() - Math.max(since, from)) / (double) HOUR_MS;
                status = e.getToStatus();
                since = Math.max(e.getAt(), from);
            }
            if (status == null && byVehicle.getOrDefault(v.getId(), List.of()).isEmpty()) status = v.getStatus();
            if (isDown(status)) hours += (to - since) / (double) HOUR_MS;
            out.put(v.getId(), hours);
        }
        return out;
    }

    private static boolean isDown(VehicleStatus s) {
        return s == VehicleStatus.OUT_OF_SERVICE || s == VehicleStatus.IN_REPAIR;
    }

    // =================== Rider performance ===================

    public List<RiderPerformance> riderPerformance(Long fromMs, Long toMs, String officeId) {
        FleetAccess.Caller c = access.staff();
        long[] range = range(fromMs, toMs);
        long from = range[0], to = range[1];
        String office = access.officeFilter(c, officeId);
        List<User> riders = core.activeRiders(c.companyId(), office);
        List<String> ids = riders.stream().map(User::getUserId).toList();
        if (ids.isEmpty()) return List.of();

        List<DeliveryAssignments> assignments = mongo.find(new Query(Criteria.where("riderInfo.riderId").in(ids)
                .and("assignedAt").gte(from).lt(to)), DeliveryAssignments.class);
        List<DeliveryAssignments> reconciled = mongo.find(new Query(Criteria.where("riderInfo.riderId").in(ids)
                .and("reconciledAt").gte(from).lt(to)), DeliveryAssignments.class);
        List<Incident> incidents = mongo.find(new Query(Criteria.where("riderId").in(ids).and("at").gte(from).lt(to)), Incident.class);
        List<RiderObservation> obs = mongo.find(new Query(Criteria.where("riderId").in(ids).and("at").gte(from).lt(to)), RiderObservation.class);
        List<Inspection> insp = mongo.find(new Query(Criteria.where("riderId").in(ids).and("at").gte(from).lt(to)), Inspection.class);
        List<Defect> reported = mongo.find(new Query(Criteria.where("reportedById").in(ids).and("reportedAt").gte(from).lt(to)), Defect.class);
        List<Defect> hidden = mongo.find(new Query(Criteria.where("riderId").in(ids).and("source").is(DefectSource.CHECK_IN)
                .and("reportedAt").gte(from).lt(to)), Defect.class);
        List<FuelEntry> fills = mongo.find(new Query(Criteria.where("riderId").in(ids).and("at").gte(from).lt(to)), FuelEntry.class);
        List<VehicleCheckout> checkouts = mongo.find(new Query(Criteria.where("riderId").in(ids).and("outAt").gte(from).lt(to)), VehicleCheckout.class);

        List<RiderPerformance> out = new ArrayList<>();
        for (User r : riders) {
            String id = r.getUserId();
            long assigned = 0, delivered = 0;
            Set<String> workDays = new HashSet<>();
            for (DeliveryAssignments a : assignments) {
                if (a.getRiderInfo() == null || !id.equals(a.getRiderInfo().getRiderId())) continue;
                workDays.add(BusinessDay.of(a.getAssignedAt()).toString());
                if (a.getParcels() == null) continue;
                assigned += a.getParcels().size();
                delivered += a.getParcels().stream().filter(ParcelInfo::isDelivered).count();
            }
            checkouts.stream().filter(co -> id.equals(co.getRiderId())).forEach(co -> workDays.add(co.getDate()));
            double expected = 0, shortfall = 0;
            for (DeliveryAssignments a : reconciled) {
                if (a.getRiderInfo() == null || !id.equals(a.getRiderInfo().getRiderId())) continue;
                expected += nz(a.getExpectedAmount());
                if (a.getVarianceAmount() != null && a.getVarianceAmount() < 0) shortfall += -a.getVarianceAmount();
            }
            out.add(new RiderPerformance(id, r.getName(), assigned, delivered, null, round(expected), round(shortfall), null,
                    incidents.stream().filter(i -> id.equals(i.getRiderId()) && i.getType() == IncidentType.ACCIDENT).count(),
                    incidents.stream().filter(i -> id.equals(i.getRiderId()) && i.getType() == IncidentType.NEAR_MISS).count(),
                    obs.stream().filter(o -> id.equals(o.getRiderId()) && SERIOUS_HABITS.contains(o.getHabit())).count(),
                    obs.stream().filter(o -> id.equals(o.getRiderId()) && MINOR_HABITS.contains(o.getHabit())).count(),
                    workDays.size(),
                    insp.stream().filter(i -> id.equals(i.getRiderId())).count(),
                    reported.stream().filter(d -> id.equals(d.getReportedById())).count(),
                    hidden.stream().filter(d -> id.equals(d.getRiderId())).count(),
                    0,
                    fills.stream().filter(f -> id.equals(f.getRiderId())).count(),
                    null, null));
        }
        return out;
    }

    // =================== Observations ===================

    public List<RiderObservation> observations(String riderId, String officeId) {
        FleetAccess.Caller c = access.staff();
        Criteria cr = FleetAccess.companyCriteria(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (!FleetAccess.blank(riderId)) cr.and("riderId").is(riderId);
        return mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "at")).limit(500), RiderObservation.class);
    }

    public RiderObservation observe(String riderId, FleetRequests.ObservationBody b) {
        FleetAccess.Caller c = access.staff();
        User rider = core.rider(c, riderId);
        if (b == null || FleetAccess.blank(b.getHabit())) throw FleetAccess.bad("habit", "Choose the habit observed.");
        String habit = b.getHabit().trim().toUpperCase();
        if (!SERIOUS_HABITS.contains(habit) && !MINOR_HABITS.contains(habit) && !"OTHER".equals(habit)) {
            throw FleetAccess.bad("habit", "Unknown habit: " + b.getHabit());
        }
        if (FleetAccess.blank(b.getNote())) throw FleetAccess.bad("note", "Describe what you saw.");
        if (b.getAction() == null) throw FleetAccess.bad("action", "Choose the action taken.");
        long now = System.currentTimeMillis();
        return mongo.insert(RiderObservation.builder()
                .companyId(c.companyId())
                .riderId(rider.getUserId())
                .riderName(rider.getName())
                .officeId(FleetCore.riderOffice(rider))
                .habit(habit)
                .note(b.getNote().trim())
                .action(b.getAction())
                .at(b.getAt() != null ? b.getAt() : now)
                .byId(c.id())
                .byName(c.name())
                .createdAt(now)
                .build());
    }

    // ---- helpers ----
    private <T> List<T> byVehicles(List<String> ids, String timeField, long from, long to, Class<T> type) {
        if (ids.isEmpty()) return List.of();
        return mongo.find(new Query(Criteria.where("vehicleId").in(ids).and(timeField).gte(from).lt(to)), type);
    }

    private static Vehicle vehicleById(List<Vehicle> vs, String id) {
        return vs.stream().filter(v -> Objects.equals(v.getId(), id)).findFirst().orElse(null);
    }

    /** Defaults: the last 30 days up to now. */
    private static long[] range(Long from, Long to) {
        long end = to != null ? to : System.currentTimeMillis();
        long start = from != null ? from : end - 30 * FleetRules.DAY_MS;
        if (start >= end) throw FleetAccess.bad("from", "'from' must be before 'to'.");
        return new long[] {start, end};
    }

    private static double nz(Double d) {
        return d == null ? 0 : d;
    }

    private static double round(double d) {
        return Math.round(d * 100.0) / 100.0;
    }
}
