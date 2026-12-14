package shortly.mandmcorp.dev.shortly.service.people;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.people.CriticalRole;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Movement;
import shortly.mandmcorp.dev.shortly.model.people.Probation;
import shortly.mandmcorp.dev.shortly.model.people.TrainingRecord;

/** HR jobs (spec Parts D–J and handout section 16). Times are Africa/Accra. */
@Component
@ConditionalOnProperty(name = "shortly.people.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class PeopleJobs {

    private final MongoTemplate mongo;
    private final PeopleCore core;
    private final AttendanceService attendance;
    private final LeaveService leave;
    private final ExitService exits;
    private final EmployeeService employees;

    /** End of day: absences, leave taken, access after the final day, threshold alerts, reminders. */
    @Scheduled(cron = "${shortly.people.nightly-cron:0 55 23 * * *}", zone = "Africa/Accra")
    public void nightly() {
        LocalDate today = PeopleRules.today();
        run("absent", () -> attendance.closeDay(today));
        run("leave taken", leave::markTaken);
        run("access after final day", exits::removeAccessAfterFinalDay);
        run("attendance alerts", this::attendanceAlerts);
        run("refresher reminders", () -> refresherReminders(today));
        run("probation check-ins", () -> checkInReminders(today));
        run("orientation reminders", this::orientationReminders);
        run("acting ends", () -> actingEnds(today));
        if (today.getDayOfWeek() == DayOfWeek.MONDAY) run("backup tests", this::backupTestReminders);
        if (today.plusDays(1).getDayOfMonth() == 1) run("retention", this::retention);
    }

    private void run(String name, java.util.function.Supplier<?> job) {
        try {
            Object n = job.get();
            log.info("HR job {}: {}", name, n);
        } catch (RuntimeException e) {
            log.error("HR job {} failed", name, e);
        }
    }

    /** Managers hear about anyone who has newly crossed the absence or lateness threshold. */
    int attendanceAlerts() {
        int n = 0;
        Set<String> companies = new HashSet<>();
        mongo.findDistinct(new Query(), "companyId", Employee.class, String.class).forEach(companies::add);
        for (String company : companies) {
            for (PeopleRules.Concern cn : attendance.concerns(company, null)) {
                String key = "attendance_alert_" + cn.employeeId() + "_" + cn.unexplained() + "_" + cn.lates();
                if (mongo.exists(new Query(Criteria.where("_id").is(key)), "people_alerts")) continue;
                mongo.insert(new org.bson.Document("_id", key).append("at", System.currentTimeMillis()), "people_alerts");
                Employee e = core.employee(cn.employeeId());
                core.notifyManagers(e.getOfficeId(), e.getName() + " has " + cn.unexplained() + " unexplained absence(s) and " + cn.lates()
                        + " late arrival(s) in the last 30 days. Please follow up (HR-012).");
                n++;
            }
        }
        return n;
    }

    int refresherReminders(LocalDate today) {
        int n = 0;
        for (TrainingRecord r : mongo.find(new Query(Criteria.where("refresherDueOn").is(today.plusDays(30).toString()).and("authorizedAt").ne(null)), TrainingRecord.class)) {
            Employee e = core.employee(r.getEmployeeId());
            if (e == null || PeopleRules.GONE_STATUSES.contains(e.getStatus())) continue;
            String skill = PeopleRules.competency(r.getCompetency()) == null ? r.getCompetency() : PeopleRules.competency(r.getCompetency()).label();
            core.notifyManagers(e.getOfficeId(), e.getName() + "'s refresher for " + skill + " is due on " + r.getRefresherDueOn() + ".");
            core.notifyEmployee(e, "Refresher due", "Your refresher for " + skill + " is due on " + r.getRefresherDueOn() + ".", "/rider/profile");
            n++;
        }
        return n;
    }

    int checkInReminders(LocalDate today) {
        int n = 0;
        for (Probation p : mongo.find(new Query(Criteria.where("decision").in(null, "EXTEND")), Probation.class)) {
            Employee e = core.employee(p.getEmployeeId());
            LocalDate start = PeopleRules.parseDate(p.getStartOn());
            if (e == null || start == null || PeopleRules.GONE_STATUSES.contains(e.getStatus())) continue;
            for (String k : PeopleRules.CHECK_IN_KEYS) {
                if (p.getCheckIns().stream().anyMatch(x -> k.equals(x.getKey()))) continue;
                LocalDate due = PeopleRules.checkInDue(start, k);
                if (due.equals(today) || due.plusDays(3).equals(today)) {
                    core.notifyManagers(e.getOfficeId(), "Probation check-in (" + k + ") for " + e.getName() + (due.equals(today) ? " is due today." : " is overdue."));
                    n++;
                }
                break;
            }
        }
        return n;
    }

    int orientationReminders() {
        int n = 0;
        for (Movement m : mongo.find(new Query(Criteria.where("status").is("COMPLETED").and("orientation").is(null).and("orientationReminded").ne(true)
                .and("completedAt").lt(System.currentTimeMillis() - 7L * 86_400_000)), Movement.class)) {
            core.notifyManagers(m.getToOfficeId(), m.getEmployeeName() + " moved to your station over a week ago; please record their orientation.");
            mongo.updateFirst(new Query(Criteria.where("_id").is(m.getId())), new Update().set("orientationReminded", true), Movement.class);
            n++;
        }
        return n;
    }

    int actingEnds(LocalDate today) {
        int n = 0;
        for (Movement m : mongo.find(new Query(Criteria.where("kind").is("ACTING").and("status").is("COMPLETED").and("actingEndReminded").ne(true)
                .and("endsOn").lt(today.toString())), Movement.class)) {
            core.notifyHq(m.getCompanyId(), m.getEmployeeName() + "'s acting appointment ended on " + m.getEndsOn() + ". End it or confirm the role.");
            mongo.updateFirst(new Query(Criteria.where("_id").is(m.getId())), new Update().set("actingEndReminded", true), Movement.class);
            n++;
        }
        return n;
    }

    int backupTestReminders() {
        int n = 0;
        long yearAgo = System.currentTimeMillis() - 365L * 86_400_000, monthAgo = System.currentTimeMillis() - 30L * 86_400_000;
        for (CriticalRole r : mongo.find(new Query(Criteria.where("backupId").ne(null)), CriticalRole.class)) {
            if (r.getLastTestedAt() != null && r.getLastTestedAt() >= yearAgo) continue;
            if (r.getTestReminderAt() != null && r.getTestReminderAt() >= monthAgo) continue;
            String text = "The backup for " + r.getTitle() + " hasn't been tested in 12 months. Record a test (HR-026).";
            core.notifyManagers(r.getOfficeId(), text);
            core.notifyHq(r.getCompanyId(), text);
            mongo.updateFirst(new Query(Criteria.where("_id").is(r.getId())), new Update().set("testReminderAt", System.currentTimeMillis()), CriticalRole.class);
            n++;
        }
        return n;
    }

    int retention() {
        int n = 0;
        List<String> companies = mongo.findDistinct(new Query(Criteria.where("status").is("ARCHIVED")), "companyId", Employee.class, String.class);
        for (String company : companies) {
            int due = employees.retentionDue(company).size();
            if (due > 0) {
                core.notifyHq(company, due + " archived staff file(s) are past the retention period. Review them for secure disposal in the HR Dashboard.");
                n += due;
            }
        }
        return n;
    }
}
