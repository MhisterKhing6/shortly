package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.enums.DeliveryStatus;
import shortly.mandmcorp.dev.shortly.enums.FuelRequestStatus;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.FuelRequest;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.CheckoutStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;
import shortly.mandmcorp.dev.shortly.model.people.Accountability;
import shortly.mandmcorp.dev.shortly.model.people.AttendanceReport;
import shortly.mandmcorp.dev.shortly.model.people.AttendanceRow;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.LeaveRequest;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;

/** Read helpers shared by the HR services: leave balance, accountability, attendance rows with reports. */
@Service
@RequiredArgsConstructor
public class PeopleQueries {

    private final MongoTemplate mongo;
    private final PeopleCore core;

    public record LeaveBalance(int year, double entitlement, double carriedOver, double used, double pending, double balance) {}

    /** entitlement + carried over − approved/taken annual days this year; pending shown separately. */
    public LeaveBalance leaveBalance(Employee e, PeopleSettings s) {
        LocalDate today = PeopleRules.today();
        int year = today.getYear();
        double entitlement = s.getAnnualLeaveDays();
        double usedThis = annualDays(e.getId(), year, List.of("APPROVED", "TAKEN"));
        double pending = annualDays(e.getId(), year, List.of("PENDING"));
        double carried = 0;
        LocalDate start = PeopleRules.parseDate(e.getStartDate());
        if (start != null && start.getYear() < year) {
            double usedPrev = annualDays(e.getId(), year - 1, List.of("APPROVED", "TAKEN"));
            carried = Math.max(0, Math.min(s.getMaxCarryOverDays(), entitlement - usedPrev));
        }
        return new LeaveBalance(year, entitlement, carried, usedThis, pending, entitlement + carried - usedThis);
    }

    private double annualDays(String employeeId, int year, List<String> statuses) {
        return mongo.find(new Query(Criteria.where("employeeId").is(employeeId).and("type").is("ANNUAL").and("status").in(statuses)
                .and("from").gte(year + "-01-01").lte(year + "-12-31")), LeaveRequest.class)
                .stream().mapToDouble(l -> l.getDays() == null ? 0 : l.getDays()).sum();
    }

    /** What the person still holds, from parcels, reconciliation, fleet check-outs and fuel requests. */
    public Accountability accountability(Employee e) {
        if (e.getUserId() == null) return Accountability.builder().build();
        String uid = e.getUserId();
        int openParcels = 0;
        for (DeliveryAssignments a : mongo.find(new Query(Criteria.where("riderInfo.riderId").is(uid)
                .and("status").in(DeliveryStatus.ASSIGNED, DeliveryStatus.ACCEPTED, DeliveryStatus.PICKED_UP)), DeliveryAssignments.class)) {
            if (a.getParcels() != null) openParcels += (int) a.getParcels().stream().filter(p -> !p.isDelivered() && !p.isReturned()).count();
        }
        double cash = 0;
        for (DeliveryAssignments a : mongo.find(new Query(Criteria.where("riderInfo.riderId").is(uid).and("payed").ne(true)
                .and("status").ne(DeliveryStatus.CANCELLED)), DeliveryAssignments.class)) {
            if (a.getParcels() != null) cash += a.getParcels().stream().filter(ParcelInfo::isDelivered).mapToDouble(ParcelInfo::getParcelAmount).sum();
        }
        boolean vehicleOut = mongo.exists(new Query(Criteria.where("riderId").is(uid).and("status").is(CheckoutStatus.OUT)), VehicleCheckout.class);
        int keysOut = (int) mongo.count(new Query(Criteria.where("riderId").is(uid).and("status").is(CheckoutStatus.RETURNED)
                .and("keysReturned").is(false)), VehicleCheckout.class);
        int fuel = (int) mongo.count(new Query(Criteria.where("riderInfo.riderId").is(uid).orOperator(
                Criteria.where("status").is(FuelRequestStatus.PENDING),
                new Criteria().andOperator(Criteria.where("status").is(FuelRequestStatus.APPROVED),
                        Criteria.where("fuelEntryId").is(null), Criteria.where("receiptUrl").is(null)))), FuelRequest.class);
        return Accountability.builder().openParcels(openParcels).cashOutstanding(Math.round(cash * 100) / 100.0)
                .vehicleOut(vehicleOut).keysOut(keysOut).openFuelAdvances(fuel).build();
    }

    /** Whether a computed clearance item is clear. */
    public static boolean clear(String key, Accountability a) {
        return switch (key) {
            case "parcels" -> a.getOpenParcels() == 0;
            case "cash" -> a.getCashOutstanding() <= 0.009;
            case "vehicle" -> !a.isVehicleOut();
            case "keys" -> a.getKeysOut() == 0;
            case "fuel" -> a.getOpenFuelAdvances() == 0;
            default -> false;
        };
    }

    public static String describe(Accountability a) {
        List<String> parts = new ArrayList<>();
        if (a.getOpenParcels() > 0) parts.add(a.getOpenParcels() + " parcel(s) still out");
        if (a.getCashOutstanding() > 0.009) parts.add(String.format("GHS %.2f not handed in", a.getCashOutstanding()));
        if (a.isVehicleOut()) parts.add("a vehicle still checked out");
        if (a.getKeysOut() > 0) parts.add(a.getKeysOut() + " key(s) not returned");
        if (a.getOpenFuelAdvances() > 0) parts.add(a.getOpenFuelAdvances() + " fuel advance(s) not settled");
        return String.join(", ", parts);
    }

    /** Attendance rows of one employee in [from, to], each with its late/absent report. */
    public List<AttendanceRow> attendance(String employeeId, LocalDate from, LocalDate to) {
        List<AttendanceRow> rows = mongo.find(new Query(Criteria.where("employeeId").is(employeeId).and("date").gte(from.toString()).lte(to.toString()))
                .with(Sort.by(Sort.Direction.DESC, "date")), AttendanceRow.class);
        attachReports(rows);
        return rows;
    }

    public void attachReports(List<AttendanceRow> rows) {
        if (rows.isEmpty()) return;
        Map<String, AttendanceReport> byKey = new HashMap<>();
        List<String> ids = rows.stream().map(AttendanceRow::getEmployeeId).distinct().toList();
        List<String> dates = rows.stream().map(AttendanceRow::getDate).distinct().toList();
        mongo.find(new Query(Criteria.where("employeeId").in(ids).and("date").in(dates).and("withdrawnAt").is(null)), AttendanceReport.class)
                .forEach(r -> byKey.put(r.getEmployeeId() + "|" + r.getDate(), r));
        for (AttendanceRow row : rows) {
            AttendanceReport r = byKey.get(row.getEmployeeId() + "|" + row.getDate());
            row.setReported(r == null ? null : r.view());
        }
    }
}
