package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.*;

/** Part K overview, payroll input (+ round-2 adjustments) and self-service /me. */
@Service
@RequiredArgsConstructor
public class OverviewService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final PeopleQueries queries;
    private final EmployeeService employees;
    private final AttendanceService attendance;
    private final RetaliationService retaliation;
    private final SuccessionService succession;
    private final CaseService cases;

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    // =================== Overview ===================

    public Map<String, Object> overview(String officeId) {
        PeopleAccess.Caller c = access.staff();
        String office = access.officeFilter(c, officeId);
        core.syncUsers(c.companyId());
        LocalDate today = PeopleRules.today();
        Criteria ec = PeopleAccess.company(c).and("status").nin("SEPARATED", "ARCHIVED");
        if (office != null) ec.and("officeId").is(office);
        List<Employee> staff = mongo.find(new Query(ec), Employee.class);
        List<Employee> working = staff.stream().filter(e -> PeopleRules.WORKING_STATUSES.contains(e.getStatus())).toList();
        List<String> ids = staff.stream().map(Employee::getId).toList();
        Map<String, Map<String, TrainingRecord>> recs = core.training(ids);
        PeopleSettings s = core.settings(c.companyId());

        Map<String, Integer> byStatus = new LinkedHashMap<>(), byRole = new LinkedHashMap<>();
        staff.forEach(e -> byStatus.merge(e.getStatus(), 1, Integer::sum));
        working.forEach(e -> byRole.merge(e.getRole(), 1, Integer::sum));

        // 30-day attendance
        List<AttendanceRow> rows = mongo.find(new Query(Criteria.where("employeeId").in(ids).and("date").gte(today.minusDays(29).toString())
                .lte(today.toString())), AttendanceRow.class);
        int present = 0, late = 0, absent = 0, onLeave = 0, excused = 0;
        Map<String, int[]> byDay = new java.util.TreeMap<>();
        for (AttendanceRow r : rows) {
            if (r.getStatus() == null || "OFF".equals(r.getStatus())) continue;
            int[] d = byDay.computeIfAbsent(r.getDate(), k -> new int[4]);
            switch (r.getStatus()) {
                case "PRESENT" -> { present++; d[0]++; }
                case "EXCUSED" -> { excused++; d[0]++; }
                case "LATE" -> { late++; d[1]++; }
                case "ABSENT" -> { absent++; d[2]++; }
                case "ON_LEAVE" -> { onLeave++; d[3]++; }
                default -> { }
            }
        }
        int rostered = present + late + absent + excused;
        Map<String, Object> att = row("rostered", rostered, "present", present, "late", late, "absent", absent, "onLeave", onLeave, "excused", excused,
                "attendanceRate", rostered == 0 ? null : round((present + late + excused) / (double) rostered),
                "punctualityRate", present + late == 0 ? null : round(present / (double) (present + late)));

        // training
        int required = 0, authorised = 0, assessed = 0, passed = 0;
        Map<String, int[]> bySkill = new LinkedHashMap<>();
        List<Map<String, Object>> readyToSignOff = new ArrayList<>(), refreshersDue = new ArrayList<>(), untrainedWorking = new ArrayList<>();
        for (Employee e : working) {
            Map<String, TrainingRecord> mine = recs.getOrDefault(e.getId(), Map.of());
            for (PeopleRules.Competency comp : PeopleRules.competenciesFor(e.getRole())) {
                required++;
                TrainingRecord r = mine.get(comp.key());
                String st = PeopleRules.trainingState(r, today);
                int[] k = bySkill.computeIfAbsent(comp.key(), x -> new int[4]);
                if (PeopleRules.signedOff(st)) { authorised++; k[0]++; }
                if (PeopleRules.REFRESHER_DUE.equals(st) || PeopleRules.LAPSED.equals(st)) k[1]++;
                if (Set.of(PeopleRules.IN_TRAINING, PeopleRules.RETRAIN, PeopleRules.READY).contains(st)) k[2]++;
                if (PeopleRules.NOT_STARTED.equals(st)) k[3]++;
                if (r != null && r.getAssessedAt() != null) { assessed++; if (Boolean.TRUE.equals(r.getAssessmentPassed())) passed++; }
                if (PeopleRules.READY.equals(st)) readyToSignOff.add(row("employeeId", e.getId(), "name", e.getName(), "competency", comp.key()));
                if (r != null && r.getRefresherDueOn() != null && PeopleRules.parseDate(r.getRefresherDueOn()).isBefore(today.plusDays(31))) {
                    refreshersDue.add(row("employeeId", e.getId(), "name", e.getName(), "competency", comp.key(), "dueOn", EpochDay.Days.toMs(r.getRefresherDueOn())));
                }
            }
            List<String> untrained = PeopleRules.untrainedControlled(e.getRole(), mine, today);
            if (!untrained.isEmpty()) untrainedWorking.add(row("employeeId", e.getId(), "name", e.getName(), "role", e.getRole(), "skills", untrained));
        }
        List<Map<String, Object>> trainingBySkill = new ArrayList<>();
        bySkill.forEach((k, v) -> trainingBySkill.add(row("skill", k, "label", PeopleRules.competency(k).label(), "signedOff", v[0],
                "refresherDue", v[1], "inProgress", v[2], "notStarted", v[3])));

        // probation check-ins due (3 days' grace)
        List<Map<String, Object>> checkInsDue = new ArrayList<>();
        Criteria pc = PeopleAccess.company(c);
        if (office != null) pc.and("officeId").is(office);
        Map<String, Employee> byId = new HashMap<>();
        staff.forEach(e -> byId.put(e.getId(), e));
        for (Probation p : mongo.find(new Query(pc), Probation.class)) {
            Employee e = byId.get(p.getEmployeeId());
            if (e == null || (p.getDecision() != null && !"EXTEND".equals(p.getDecision()))) continue;
            LocalDate start = PeopleRules.parseDate(p.getStartOn());
            for (String k : PeopleRules.CHECK_IN_KEYS) {
                if (p.getCheckIns().stream().anyMatch(x -> k.equals(x.getKey()))) continue;
                LocalDate due = PeopleRules.checkInDue(start, k);
                if (!due.isAfter(today.plusDays(3))) checkInsDue.add(row("employeeId", e.getId(), "name", e.getName(), "key", k,
                        "dueOn", EpochDay.Days.toMs(due.toString()), "overdue", due.plusDays(3).isBefore(today)));
                break;
            }
        }

        // leave, cases, exits, files, contracts, today
        Criteria scope = PeopleAccess.company(c);
        if (office != null) scope.and("officeId").is(office);
        long leavePending = mongo.count(Query.query(Criteria.where("companyId").is(c.companyId()).and("status").is("PENDING")
                .and("officeId").in(office == null ? officesOf(staff) : List.of(office))), LeaveRequest.class);
        Criteria caseCr = Criteria.where("companyId").is(c.companyId()).and("status").ne("CLOSED");
        if (office != null) caseCr.and("officeId").is(office);
        if (!c.isAdmin()) caseCr.and("routedTo").ne("HQ");
        long openCases = mongo.count(new Query(caseCr), HrCase.class);
        List<Map<String, Object>> openExits = new ArrayList<>();
        Criteria xc = Criteria.where("companyId").is(c.companyId()).and("status").is("OPEN");
        if (office != null) xc.and("officeId").is(office);
        for (Exit x : mongo.find(new Query(xc), Exit.class)) {
            Employee e = core.employee(x.getEmployeeId());
            if (e == null) continue;
            int outstanding = ExitService.outstanding(true, queries.accountability(e), x.getClearance(), x.getWaived(), x.getAccessRemovedAt() != null).size();
            openExits.add(row("exitId", x.getId(), "employeeId", e.getId(), "name", e.getName(), "finalDay", EpochDay.Days.toMs(x.getFinalDay()), "outstanding", outstanding));
        }
        List<Map<String, Object>> incompleteFiles = new ArrayList<>(), contractsEnding = new ArrayList<>();
        for (Employee e : staff) {
            core.present(e, c.isAdmin());
            if (e.getFileHave() < e.getFileRequired()) incompleteFiles.add(row("employeeId", e.getId(), "name", e.getName(), "have", e.getFileHave(), "required", e.getFileRequired()));
            LocalDate end = PeopleRules.parseDate(e.getEndDate());
            if (end != null && !end.isBefore(today) && !end.isAfter(today.plusDays(45))) contractsEnding.add(row("employeeId", e.getId(), "name", e.getName(), "endDate", EpochDay.Days.toMs(e.getEndDate())));
        }
        List<Map<String, Object>> lateToday = new ArrayList<>(), absentToday = new ArrayList<>();
        for (AttendanceRow r : rows) {
            if (!today.toString().equals(r.getDate()) && !today.minusDays(1).toString().equals(r.getDate())) continue;
            Employee e = byId.get(r.getEmployeeId());
            if (e == null) continue;
            if ("LATE".equals(r.getStatus()) && today.toString().equals(r.getDate())) lateToday.add(row("employeeId", e.getId(), "name", e.getName(), "clockInAt", r.getClockInAt()));
            if ("ABSENT".equals(r.getStatus())) absentToday.add(row("employeeId", e.getId(), "name", e.getName(), "date", r.getDate()));
        }
        List<Map<String, Object>> noBackup = new ArrayList<>(), backupTestDue = new ArrayList<>();
        Criteria crc = Criteria.where("companyId").is(c.companyId());
        if (office != null) crc.and("officeId").is(office);
        long yearAgo = System.currentTimeMillis() - 365L * 86_400_000;
        for (CriticalRole r : mongo.find(new Query(crc), CriticalRole.class)) {
            if (r.getBackupId() == null) noBackup.add(row("id", r.getId(), "title", r.getTitle()));
            else if (r.getLastTestedAt() == null || r.getLastTestedAt() < yearAgo) backupTestDue.add(row("id", r.getId(), "title", r.getTitle()));
        }
        List<Map<String, Object>> orientationDue = new ArrayList<>();
        Criteria mc = Criteria.where("companyId").is(c.companyId()).and("status").is("COMPLETED").and("orientation").is(null)
                .and("completedAt").lt(System.currentTimeMillis() - 7L * 86_400_000);
        if (office != null) mc.and("toOfficeId").is(office);
        for (Movement m : mongo.find(new Query(mc), Movement.class)) orientationDue.add(row("movementId", m.getId(), "employeeId", m.getEmployeeId(), "name", m.getEmployeeName()));

        Map<String, Object> attention = row("checkInsDue", checkInsDue, "readyToSignOff", readyToSignOff, "refreshersDue", refreshersDue,
                "untrainedWorking", untrainedWorking, "leavePending", leavePending, "openCases", openCases, "openExits", openExits,
                "incompleteFiles", incompleteFiles, "contractsEnding", contractsEnding, "lateToday", lateToday, "absentToday", absentToday,
                "criticalRolesWithoutBackup", noBackup, "backupTestDue", backupTestDue, "orientationDue", orientationDue,
                "reportedToday", mongo.count(new Query(Criteria.where("employeeId").in(ids).and("date").is(today.toString()).and("withdrawnAt").is(null)), AttendanceReport.class),
                "attendanceConcerns", attendance.concerns(c.companyId(), office));
        if (c.isAdmin()) attention.put("watchOpen", retaliation.openCount(c.companyId(), office));

        // charts
        List<Map<String, Object>> attendanceByDay = new ArrayList<>();
        byDay.forEach((d, v) -> attendanceByDay.add(row("date", d, "onTime", v[0], "late", v[1], "absent", v[2], "onLeave", v[3])));
        Map<String, int[]> leaveAgg = new LinkedHashMap<>();
        Criteria lc = Criteria.where("employeeId").in(ids).and("status").in("APPROVED", "TAKEN").and("from").gte(today.minusDays(90).toString());
        for (LeaveRequest l : mongo.find(new Query(lc), LeaveRequest.class)) {
            int[] a = leaveAgg.computeIfAbsent(l.getType(), k -> new int[2]);
            a[0] += l.getDays() == null ? 0 : l.getDays();
            a[1]++;
        }
        List<Map<String, Object>> leaveByType = new ArrayList<>();
        leaveAgg.forEach((t, a) -> leaveByType.add(row("type", t, "days", a[0], "requests", a[1])));
        Map<String, Review> latestFinal = new HashMap<>();
        for (Review r : mongo.find(new Query(Criteria.where("employeeId").in(ids).and("status").is("FINAL")), Review.class)) {
            Review cur = latestFinal.get(r.getEmployeeId());
            if (cur == null || (r.getFinalisedAt() != null && cur.getFinalisedAt() != null && r.getFinalisedAt() > cur.getFinalisedAt())) latestFinal.put(r.getEmployeeId(), r);
        }
        Map<String, Integer> bands = new LinkedHashMap<>();
        for (String b : List.of("Unsatisfactory", "Needs improvement", "Good", "Excellent")) bands.put(b, 0);
        latestFinal.values().forEach(r -> bands.merge(PeopleRules.band(PeopleRules.total(r)), 1, Integer::sum));
        List<Map<String, Object>> reviewBands = new ArrayList<>();
        bands.forEach((b, n) -> reviewBands.add(row("band", b, "count", n)));

        Criteria exitCr = Criteria.where("companyId").is(c.companyId()).and("createdAt").gte(System.currentTimeMillis() - 365L * 86_400_000);
        if (office != null) exitCr.and("officeId").is(office);
        return row("headcount", row("total", working.size(), "byStatus", byStatus, "byRole", byRole),
                "attendance", att,
                "training", row("required", required, "authorised", authorised, "assessed", assessed, "passed", passed,
                        "passRate", assessed == 0 ? null : round(passed / (double) assessed)),
                "exits12m", mongo.count(new Query(exitCr), Exit.class),
                "attention", attention,
                "charts", row("attendanceByDay", attendanceByDay, "trainingBySkill", trainingBySkill, "leaveByType", leaveByType, "reviewBands", reviewBands));
    }

    private static List<String> officesOf(List<Employee> staff) {
        return staff.stream().map(Employee::getOfficeId).filter(Objects::nonNull).distinct().toList();
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    // =================== Payroll ===================

    private boolean closed(String companyId, String month) {
        return mongo.exists(new Query(Criteria.where("_id").is(PeopleCore.key(companyId) + "_" + month)), PayrollMonth.class);
    }

    public List<Map<String, Object>> payrollInput(String month, String officeId) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Payroll input is for HQ only.");
        YearMonth ym;
        try {
            ym = YearMonth.parse(month == null || month.isBlank() ? YearMonth.now(PeopleRules.ZONE).toString() : month);
        } catch (RuntimeException e) {
            throw PeopleAccess.bad("month", "Use yyyy-mm");
        }
        LocalDate first = ym.atDay(1), last = ym.atEndOfMonth();
        PeopleSettings s = core.settings(c.companyId());
        Criteria ec = PeopleAccess.company(c).and("status").ne("ARCHIVED").and("startDate").lte(last.toString());
        if (officeId != null && !officeId.isBlank()) ec.and("officeId").is(officeId);
        List<Map<String, Object>> out = new ArrayList<>();
        boolean isClosed = closed(c.companyId(), ym.toString());
        for (Employee e : mongo.find(new Query(ec).with(Sort.by("name")), Employee.class)) {
            Exit exit = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId())).with(Sort.by(Sort.Direction.DESC, "createdAt")), Exit.class);
            LocalDate finalDay = exit == null ? null : PeopleRules.parseDate(exit.getFinalDay());
            if ("SEPARATED".equals(e.getStatus()) && (finalDay == null || finalDay.isBefore(first))) continue;
            LocalDate start = PeopleRules.parseDate(e.getStartDate());
            LocalDate from = start.isAfter(first) ? start : first;
            LocalDate to = finalDay != null && finalDay.isBefore(last) ? finalDay : last;
            int expected = to.isBefore(from) ? 0 : PeopleRules.workingDays(from, to, Boolean.TRUE.equals(s.getWorkSaturday()), s.getPublicHolidays());
            List<AttendanceRow> rows = mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("date").gte(first.toString()).lte(last.toString())), AttendanceRow.class);
            queries.attachReports(rows);
            long worked = rows.stream().filter(r -> Set.of("PRESENT", "LATE", "EXCUSED").contains(r.getStatus())).count();
            long absences = rows.stream().filter(r -> "ABSENT".equals(r.getStatus())).count();
            long unexplained = rows.stream().filter(r -> "ABSENT".equals(r.getStatus()) && r.getReported() == null && PeopleRules.blank(r.getReason())).count();
            int unpaid = 0;
            for (LeaveRequest l : mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("type").is("UNPAID").and("status").in("APPROVED", "TAKEN")
                    .and("from").lte(last.toString()).and("to").gte(first.toString())), LeaveRequest.class)) {
                LocalDate lf = PeopleRules.parseDate(l.getFrom()), lt = PeopleRules.parseDate(l.getTo());
                unpaid += PeopleRules.workingDays(lf.isBefore(first) ? first : lf, lt.isAfter(last) ? last : lt, Boolean.TRUE.equals(s.getWorkSaturday()), s.getPublicHolidays());
            }
            List<SalaryChange> changes = mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("effectiveOn").gte(first.toString()).lte(last.toString())), SalaryChange.class);
            List<PayAdjustment> adj = mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("month").is(ym.toString()).and("reversedAt").is(null)), PayAdjustment.class);
            double overtime = sum(adj, "OVERTIME"), variable = sum(adj, "VARIABLE"), deductions = sum(adj, "DEDUCTION");
            List<Recognition> rewards = mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("month").is(ym.toString()).and("amount").gt(0)), Recognition.class);
            List<String> flags = new ArrayList<>();
            if (!start.isBefore(first)) flags.add("New hire this month: pro-rate");
            if ((finalDay != null && !finalDay.isAfter(last) && !finalDay.isBefore(first))
                    || (PeopleRules.parseDate(e.getEndDate()) != null && !PeopleRules.parseDate(e.getEndDate()).isAfter(last) && !PeopleRules.parseDate(e.getEndDate()).isBefore(first))) {
                flags.add("Leaving this month");
            }
            if ("SUSPENDED".equals(e.getStatus())) flags.add("Suspended");
            if (!e.isAccessActive() && !"SEPARATED".equals(e.getStatus())) flags.add("No ParcelFlow access while on payroll");
            if (unexplained >= 3) flags.add(unexplained + " unexplained absences");
            if (!rewards.isEmpty()) flags.add("Recognition reward to pay: GHS " + PeopleRules.fmt(rewards.stream().mapToDouble(Recognition::getAmount).sum()));
            if (e.getMonthlySalary() != null && deductions > e.getMonthlySalary() / 3) flags.add("Deductions over a third of salary: confirm with the employee");
            out.add(row("employeeId", e.getId(), "staffNo", e.getStaffNo(), "name", e.getName(), "officeId", e.getOfficeId(), "officeName", e.getOfficeName(),
                    "role", e.getRole(), "status", e.getStatus(), "monthlySalary", e.getMonthlySalary(), "allowances", e.getAllowances(),
                    "daysExpected", expected, "daysWorked", worked, "unpaidLeaveDays", unpaid, "absences", absences, "unexplainedAbsences", unexplained,
                    "salaryChanges", changes, "adjustments", adj, "overtime", overtime, "variablePay", variable, "deductions", deductions,
                    "recognitionRewards", rewards, "flags", flags, "monthClosed", isClosed));
        }
        return out;
    }

    private static double sum(List<PayAdjustment> adj, String kind) {
        return adj.stream().filter(a -> kind.equals(a.getKind())).mapToDouble(a -> a.getAmount() == null ? 0 : a.getAmount()).sum();
    }

    public PayAdjustment addAdjustment(PeopleRequests.PayAdjustmentBody b) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can add payroll adjustments.");
        if (b == null || PeopleRules.blank(b.getEmployeeId())) throw PeopleAccess.bad("employeeId", "Choose the staff member");
        Employee e = employees.visible(c, b.getEmployeeId());
        PeopleAccess.requireWritable(e);
        PeopleAccess.checkFields(PeopleRules.payAdjustmentProblems(b.getKind(), b.getAmount(), b.getHours(), b.getReason(), b.getMonth(), e.getMonthlySalary()));
        if (closed(c.companyId(), b.getMonth())) throw PeopleAccess.conflict("This month has been sent to payroll");
        PayAdjustment a = mongo.insert(PayAdjustment.builder().companyId(c.companyId()).employeeId(e.getId()).month(b.getMonth()).kind(b.getKind())
                .amount(b.getAmount()).hours(b.getHours()).reason(b.getReason().trim()).evidenceUrl(b.getEvidenceUrl())
                .approvedByName(c.name()).at(System.currentTimeMillis()).build());
        core.timeline(e, "Payroll " + b.getKind().toLowerCase() + " GHS " + PeopleRules.fmt(b.getAmount()) + " for " + b.getMonth(), c.name());
        return a;
    }

    public PayAdjustment reverseAdjustment(String id) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can change payroll adjustments.");
        PayAdjustment a = mongo.findById(id, PayAdjustment.class);
        if (a == null || !Objects.equals(a.getCompanyId(), c.companyId())) throw PeopleAccess.notFound("Adjustment not found");
        if (a.getReversedAt() != null) throw PeopleAccess.conflict("This adjustment was already removed.");
        if (closed(c.companyId(), a.getMonth())) throw PeopleAccess.conflict("This month has been sent to payroll");
        a.setReversedAt(System.currentTimeMillis());
        a.setReversedByName(c.name());
        core.timeline(core.employee(a.getEmployeeId()), "Payroll " + a.getKind().toLowerCase() + " for " + a.getMonth() + " reversed", c.name());
        return mongo.save(a);
    }

    public PayrollMonth closeMonth(String month) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can send a month to payroll.");
        try {
            YearMonth.parse(month);
        } catch (RuntimeException e) {
            throw PeopleAccess.bad("month", "Use yyyy-mm");
        }
        try {
            return mongo.insert(PayrollMonth.builder().id(PeopleCore.key(c.companyId()) + "_" + month).companyId(c.companyId()).month(month)
                    .closedAt(System.currentTimeMillis()).closedByName(c.name()).build());
        } catch (DuplicateKeyException e) {
            throw PeopleAccess.conflict("This month has already been sent to payroll.");
        }
    }

    // =================== Me ===================

    public Map<String, Object> me() {
        PeopleAccess.Caller c = access.self();
        Employee e = core.employeeForUser(c.user());
        if (e == null) throw PeopleAccess.notFound("No staff file for this account");
        LocalDate today = PeopleRules.today();
        Map<String, TrainingRecord> mine = core.training(e.getId());
        List<Map<String, Object>> training = new ArrayList<>();
        for (PeopleRules.Competency comp : PeopleRules.competenciesFor(e.getRole())) {
            TrainingRecord r = mine.get(comp.key());
            training.add(row("competency", comp.key(), "label", comp.label(), "controlled", comp.controlled(),
                    "state", PeopleRules.trainingState(r, today), "record", r));
        }
        Probation p = core.probation(e.getId());
        PeopleSettings s = core.settings(e.getCompanyId());
        List<Review> reviews = mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("status").in("DISCUSSED", "FINAL"))
                .with(Sort.by(Sort.Direction.DESC, "period")), Review.class);
        reviews.forEach(r -> r.setTotal(PeopleRules.total(r)));
        List<HrCase> myCases = cases.mine(e.getId());
        String q = PerformanceService.currentQuarter(today);
        List<Map<String, Object>> colleagues = new ArrayList<>();
        for (Employee x : mongo.find(new Query(Criteria.where("companyId").is(e.getCompanyId()).and("officeId").is(e.getOfficeId())
                .and("status").in(PeopleRules.WORKING_STATUSES).and("_id").ne(e.getId())).with(Sort.by("name")), Employee.class)) {
            colleagues.add(row("id", x.getId(), "name", x.getName(), "role", x.getRole(), "jobTitle", x.getJobTitle()));
        }
        core.present(e, true);
        return row("employee", e, "training", training,
                "attendance", queries.attendance(e.getId(), today.minusDays(13), today),
                "reports", attendance.myReports(e.getId()),
                "leave", mongo.find(new Query(Criteria.where("employeeId").is(e.getId())).with(Sort.by(Sort.Direction.DESC, "from")), LeaveRequest.class),
                "leaveBalance", queries.leaveBalance(e, s),
                "reviews", reviews,
                "concerns", myCases.stream().filter(x -> "GRIEVANCE".equals(x.getKind())).toList(),
                "cases", myCases.stream().filter(x -> !"GRIEVANCE".equals(x.getKind())).toList(),
                "probation", p != null && (p.getDecision() == null || "EXTEND".equals(p.getDecision())) ? p : null,
                "kpiPlans", mongo.find(new Query(Criteria.where("employeeId").is(e.getId()).and("period").in(q, PerformanceService.nextPeriod(q))), KpiPlan.class),
                "colleagues", colleagues,
                "settings", row("annualLeaveDays", s.getAnnualLeaveDays(), "leaveNoticeDays", s.getLeaveNoticeDays(), "maxCarryOverDays", s.getMaxCarryOverDays(),
                        "workSaturday", s.getWorkSaturday(), "publicHolidays", s.getPublicHolidays()));
    }
}
