package shortly.mandmcorp.dev.shortly.service.people;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.people.AttendanceReport;
import shortly.mandmcorp.dev.shortly.model.people.AttendanceRow;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.LeaveRequest;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;

/** Part F attendance with round-2 late/absent reports. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AttendanceService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final PeopleQueries queries;
    private final EmployeeService employees;

    private AttendanceRow row(Employee e, LocalDate day) {
        return mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("date").is(day.toString())), AttendanceRow.class);
    }

    private String shift(Employee e, PeopleSettings s) {
        return PeopleRules.isHHmm(e.getShiftStart()) ? e.getShiftStart() : PeopleRules.defaultShift(e.getRole(), s.getDefaultShiftStart());
    }

    private AttendanceRow clockIn(Employee e, long at, String source) {
        PeopleSettings s = core.settings(e.getCompanyId());
        LocalDate day = Instant.ofEpochMilli(at).atZone(PeopleRules.ZONE).toLocalDate();
        String shift = shift(e, s);
        AttendanceRow r = AttendanceRow.builder().companyId(e.getCompanyId()).employeeId(e.getId()).officeId(e.getOfficeId())
                .date(day.toString()).shiftStart(shift).clockInAt(at).source(source)
                .status(PeopleRules.attendanceStatusOf(day.toString(), shift, at, s.getLateGraceMinutes())).build();
        try {
            return mongo.insert(r);
        } catch (DuplicateKeyException dup) {
            return null;
        }
    }

    /** The first time a rider goes online each day clocks them in (never throws). */
    public void riderOnline(User rider) {
        try {
            Employee e = core.employeeForUser(rider);
            if (e == null || "ARCHIVED".equals(e.getStatus())) return;
            AttendanceRow existing = row(e, PeopleRules.today());
            if (existing == null) clockIn(e, System.currentTimeMillis(), "RIDER_ONLINE");
            else if (existing.getClockInAt() == null) {
                PeopleSettings s = core.settings(e.getCompanyId());
                existing.setClockInAt(System.currentTimeMillis());
                existing.setSource("RIDER_ONLINE");
                existing.setStatus(PeopleRules.attendanceStatusOf(existing.getDate(), existing.getShiftStart(), existing.getClockInAt(), s.getLateGraceMinutes()));
                mongo.save(existing);
            }
        } catch (RuntimeException ex) {
            log.warn("Rider clock-in failed for {}: {}", rider.getUserId(), ex.getMessage());
        }
    }

    public AttendanceRow meClockIn() {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        if (e == null) throw PeopleAccess.notFound("No staff file for this account");
        PeopleAccess.requireWritable(e);
        AttendanceRow existing = row(e, PeopleRules.today());
        if (existing != null && existing.getClockInAt() != null) throw PeopleAccess.conflict("You're already clocked in today.");
        if (existing != null) mongo.remove(existing);
        AttendanceRow r = clockIn(e, System.currentTimeMillis(), "STAFF_LOGIN");
        if (r == null) throw PeopleAccess.conflict("You're already clocked in today.");
        return r;
    }

    public AttendanceRow meClockOut() {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        if (e == null) throw PeopleAccess.notFound("No staff file for this account");
        AttendanceRow r = row(e, PeopleRules.today());
        if (r == null || r.getClockInAt() == null) throw PeopleAccess.badRequest("You haven't clocked in today.");
        r.setClockOutAt(System.currentTimeMillis());
        return mongo.save(r);
    }

    /** Register for a day: every working employee, "OFF" before they arrive. */
    public List<AttendanceRow> day(String date, String officeId) {
        PeopleAccess.Caller c = access.staff();
        LocalDate day = date == null || date.isBlank() ? PeopleRules.today() : PeopleRules.parseDate(date);
        if (day == null) throw PeopleAccess.bad("date", "Use yyyy-mm-dd");
        List<Employee> staff = employees.list(officeId, null, null, null, false, false).stream()
                .filter(e -> PeopleRules.WORKING_STATUSES.contains(e.getStatus())).toList();
        Map<String, AttendanceRow> rows = new HashMap<>();
        mongo.find(new Query(Criteria.where("employeeId").in(staff.stream().map(Employee::getId).toList()).and("date").is(day.toString())), AttendanceRow.class)
                .forEach(r -> rows.put(r.getEmployeeId(), r));
        PeopleSettings s = core.settings(c.companyId());
        List<AttendanceRow> out = new ArrayList<>();
        for (Employee e : staff) {
            AttendanceRow r = rows.get(e.getId());
            if (r == null) {
                LeaveRequest l = core.leaveOn(e.getId(), day);
                r = AttendanceRow.builder().employeeId(e.getId()).officeId(e.getOfficeId()).date(day.toString()).shiftStart(shift(e, s))
                        .status(l != null ? "ON_LEAVE" : "OFF").build();
            }
            r.setEmployeeName(e.getName());
            r.setRole(e.getRole());
            out.add(r);
        }
        queries.attachReports(out);
        return out;
    }

    public List<AttendanceRow> range(String from, String to, String employeeId) {
        PeopleAccess.Caller c = access.staff();
        LocalDate f = PeopleRules.parseDate(from), t = PeopleRules.parseDate(to);
        if (f == null || t == null || t.isBefore(f)) throw PeopleAccess.badRequest("Give from and to as yyyy-mm-dd, from first.");
        Criteria cr = PeopleAccess.company(c).and("date").gte(f.toString()).lte(t.toString());
        if (employeeId != null && !employeeId.isBlank()) { employees.visible(c, employeeId); cr.and("employeeId").is(employeeId); }
        String office = access.officeFilter(c, null);
        if (office != null) cr.and("officeId").is(office);
        List<AttendanceRow> rows = mongo.find(new Query(cr).with(Sort.by("date")), AttendanceRow.class);
        Map<String, Employee> cache = new HashMap<>();
        rows.forEach(r -> {
            Employee e = cache.computeIfAbsent(r.getEmployeeId(), core::employee);
            if (e != null) { r.setEmployeeName(e.getName()); r.setRole(e.getRole()); }
        });
        queries.attachReports(rows);
        return rows;
    }

    public AttendanceRow correct(String employeeId, String date, PeopleRequests.AttendanceFix b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = employees.visible(c, employeeId);
        PeopleAccess.requireWritable(e);
        LocalDate day = PeopleRules.parseDate(date);
        if (day == null) throw PeopleAccess.badRequest("Use yyyy-mm-dd for the date.");
        if (day.isAfter(PeopleRules.today())) throw PeopleAccess.badRequest("You can't record attendance for a future day.");
        if (b == null || b.getStatus() == null || !List.of("PRESENT", "LATE", "ABSENT", "ON_LEAVE", "EXCUSED", "OFF").contains(b.getStatus())) {
            throw PeopleAccess.bad("status", "Choose the status");
        }
        if (PeopleRules.blank(b.getReason())) throw PeopleAccess.bad("reason", "Give the reason for the correction");
        PeopleSettings s = core.settings(e.getCompanyId());
        AttendanceRow r = row(e, day);
        if (r == null) r = AttendanceRow.builder().companyId(e.getCompanyId()).employeeId(e.getId()).officeId(e.getOfficeId())
                .date(day.toString()).shiftStart(shift(e, s)).source("REGISTER").build();
        else r.setSource("CORRECTION");
        if (b.getClockInAt() != null) r.setClockInAt(b.getClockInAt());
        if (b.getClockOutAt() != null) r.setClockOutAt(b.getClockOutAt());
        String status = b.getStatus();
        if (("PRESENT".equals(status) || "LATE".equals(status)) && r.getClockInAt() != null) {
            status = PeopleRules.attendanceStatusOf(r.getDate(), r.getShiftStart(), r.getClockInAt(), s.getLateGraceMinutes());
        }
        String before = r.getStatus();
        r.setStatus(status);
        r.setReason(b.getReason().trim());
        r.setCorrectedByName(c.name());
        r = mongo.save(r);
        core.timeline(e, "Attendance " + day + ": " + (before == null ? "" : before + " → ") + status + " (" + b.getReason().trim() + ")", c.name());
        return r;
    }

    // ---- Round 2: late/absent reports ----

    public AttendanceReport.View report(PeopleRequests.ReportBody b) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        if (e == null) throw PeopleAccess.notFound("No staff file for this account");
        PeopleAccess.requireWritable(e);
        LocalDate day = b == null ? null : PeopleRules.parseDate(b.getDate());
        PeopleAccess.checkFields(PeopleRules.attendanceReportProblems(day, b == null ? null : b.getKind(), b == null ? null : b.getReason(),
                b == null ? null : b.getExpectedAt(), PeopleRules.today(), false));
        LeaveRequest l = core.leaveOn(e.getId(), day);
        if (l != null) throw PeopleAccess.badRequest("You're on approved leave that day");
        AttendanceReport r = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("date").is(day.toString())), AttendanceReport.class);
        if (r == null) r = AttendanceReport.builder().companyId(e.getCompanyId()).employeeId(e.getId()).date(day.toString()).build();
        r.setOfficeId(e.getOfficeId());
        r.setKind(b.getKind());
        r.setReason(b.getReason().trim());
        r.setExpectedAt("LATE".equals(b.getKind()) ? b.getExpectedAt() : null);
        r.setAt(System.currentTimeMillis());
        r.setWithdrawnAt(null);
        r = mongo.save(r);
        core.timeline(e, "Reported " + b.getKind().toLowerCase() + " for " + day + ": " + r.getReason(), e.getName());
        core.notifyManagers(e.getOfficeId(), e.getName() + " reports " + ("LATE".equals(b.getKind()) ? "they'll be late on " + day + ", arriving about " + b.getExpectedAt()
                : "they'll be absent on " + day) + ": " + r.getReason());
        return r.view();
    }

    public void withdrawReport(String date) {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        LocalDate day = PeopleRules.parseDate(date);
        if (e == null || day == null) throw PeopleAccess.notFound("Report not found");
        if (day.isBefore(PeopleRules.today())) throw PeopleAccess.badRequest("A report for a past day can't be withdrawn.");
        AttendanceReport r = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("date").is(day.toString()).and("withdrawnAt").is(null)), AttendanceReport.class);
        if (r == null) throw PeopleAccess.notFound("Report not found");
        r.setWithdrawnAt(System.currentTimeMillis());
        mongo.save(r);
        core.timeline(e, "Withdrew the " + r.getKind().toLowerCase() + " report for " + day, e.getName());
    }

    public List<AttendanceReport.View> myReports(String employeeId) {
        return mongo.find(new Query(Criteria.where("employeeId").is(employeeId).and("date").gte(PeopleRules.today().toString()).and("withdrawnAt").is(null))
                .with(Sort.by("date")), AttendanceReport.class).stream().map(AttendanceReport::view).toList();
    }

    /** Staff over the absence or lateness threshold in the last 30 days (round 2). */
    public List<PeopleRules.Concern> concerns(String companyId, String officeId) {
        PeopleSettings s = core.settings(companyId);
        LocalDate today = PeopleRules.today();
        Criteria cr = Criteria.where("companyId").is(companyId).and("date").gte(today.minusDays(29).toString()).lte(today.toString())
                .and("status").in("ABSENT", "LATE");
        if (officeId != null) cr.and("officeId").is(officeId);
        List<AttendanceRow> rows = mongo.find(new Query(cr), AttendanceRow.class);
        queries.attachReports(rows);
        Map<String, int[]> agg = new HashMap<>();
        for (AttendanceRow r : rows) {
            int[] a = agg.computeIfAbsent(r.getEmployeeId(), k -> new int[3]);
            if ("ABSENT".equals(r.getStatus())) {
                a[1]++;
                if (r.getReported() == null && PeopleRules.blank(r.getReason())) a[0]++;
            } else a[2]++;
        }
        List<PeopleRules.Concern> out = new ArrayList<>();
        for (Map.Entry<String, int[]> en : agg.entrySet()) {
            int[] a = en.getValue();
            if (a[0] >= s.getAbsenceAlertCount() || a[2] >= s.getLateAlertCount()) {
                Employee e = core.employee(en.getKey());
                if (e != null && !PeopleRules.GONE_STATUSES.contains(e.getStatus())) out.add(new PeopleRules.Concern(e.getId(), e.getName(), a[0], a[1], a[2]));
            }
        }
        return out;
    }

    /** Nightly (end of day): ABSENT for working staff with no clock-in on a working day; OFF on days off. */
    public int closeDay(LocalDate day) {
        int n = 0;
        for (Employee e : mongo.find(new Query(Criteria.where("status").in(PeopleRules.WORKING_STATUSES)), Employee.class)) {
            if (PeopleRules.parseDate(e.getStartDate()) != null && day.isBefore(PeopleRules.parseDate(e.getStartDate()))) continue;
            if (row(e, day) != null) continue;
            PeopleSettings s = core.settings(e.getCompanyId());
            boolean working = PeopleRules.isWorkingDay(day, Boolean.TRUE.equals(s.getWorkSaturday()), s.getPublicHolidays());
            String status = !working ? "OFF" : core.leaveOn(e.getId(), day) != null || "ON_LEAVE".equals(e.getStatus()) ? "ON_LEAVE" : "ABSENT";
            try {
                mongo.insert(AttendanceRow.builder().companyId(e.getCompanyId()).employeeId(e.getId()).officeId(e.getOfficeId()).date(day.toString())
                        .shiftStart(shift(e, s)).source("REGISTER").status(status).build());
                n++;
            } catch (DuplicateKeyException ignored) {
                // a clock-in arrived meanwhile
            }
        }
        return n;
    }

    static boolean same(Object a, Object b) { return Objects.equals(a, b); }
}
