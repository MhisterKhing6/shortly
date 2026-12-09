package shortly.mandmcorp.dev.shortly.controller.people;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.*;
import shortly.mandmcorp.dev.shortly.service.people.*;

/** HR Dashboard endpoints for managers (/api-frontdesk/people) and HQ (/api-admin/people). Scope comes from the role. */
public abstract class StaffPeopleEndpoints {

    @Autowired protected EmployeeService employees;
    @Autowired protected TrainingService training;
    @Autowired protected ProbationService probation;
    @Autowired protected AttendanceService attendance;
    @Autowired protected LeaveService leave;
    @Autowired protected PerformanceService performance;
    @Autowired protected CaseService cases;
    @Autowired protected MoveService moves;
    @Autowired protected ExitService exits;
    @Autowired protected SuccessionService succession;
    @Autowired protected OverviewService overview;
    @Autowired protected RetaliationService retaliation;

    // ---- B ----
    @GetMapping("/settings") public PeopleSettings settings() { return employees.settings(); }
    @PutMapping("/settings") public PeopleSettings saveSettings(@RequestBody PeopleSettings b) { return employees.saveSettings(b); }
    @PostMapping(value = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, String> upload(@RequestParam("file") MultipartFile file) { return employees.upload(file); }

    // ---- C ----
    @GetMapping("/employees")
    public List<Employee> employees(@RequestParam(required = false) String officeId, @RequestParam(required = false) String status,
                                    @RequestParam(required = false) String role, @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "false") boolean includeSeparated,
                                    @RequestParam(defaultValue = "false") boolean includeArchived) {
        return employees.list(officeId, status, role, q, includeSeparated, includeArchived);
    }
    @PostMapping("/employees") public Employee create(@RequestBody PeopleRequests.EmployeeInput b) { return employees.create(b); }
    @GetMapping("/employees/{id}") public EmployeeService.EmployeeDetail detail(@PathVariable String id) { return employees.detail(id); }
    @PutMapping("/employees/{id}") public Employee update(@PathVariable String id, @RequestBody PeopleRequests.EmployeeInput b) { return employees.update(id, b); }
    @PostMapping("/employees/{id}/salary") public Employee salary(@PathVariable String id, @RequestBody PeopleRequests.SalaryBody b) { return employees.salary(id, b); }
    @PostMapping("/employees/{id}/status") public Employee status(@PathVariable String id, @RequestBody PeopleRequests.StatusBody b) { return employees.status(id, b); }
    @PostMapping("/employees/{id}/onboarding") public Employee onboarding(@PathVariable String id, @RequestBody PeopleRequests.OnboardingBody b) { return employees.onboarding(id, b); }
    @PostMapping("/employees/{id}/documents") public FileDoc document(@PathVariable String id, @RequestBody PeopleRequests.DocumentBody b) { return employees.addDocument(id, b); }
    @PostMapping("/employees/{id}/end-assessment") public Employee endAssessment(@PathVariable String id, @RequestBody PeopleRequests.EndAssessmentBody b) { return employees.endAssessment(id, b); }
    @PostMapping("/employees/{id}/archive") public Employee archive(@PathVariable String id) { return employees.archive(id); }
    @PostMapping("/employees/{id}/dispose") public Disposal dispose(@PathVariable String id) { return employees.dispose(id); }
    @GetMapping("/retention-due") public List<EmployeeService.RetentionRow> retentionDue() { return employees.retentionDue(); }

    // ---- D ----
    @GetMapping("/training") public TrainingService.Matrix training(@RequestParam(required = false) String officeId, @RequestParam(required = false) String competency) { return training.matrix(officeId, competency); }
    @PostMapping("/employees/{id}/training/{competency}/steps") public TrainingRecord step(@PathVariable String id, @PathVariable String competency, @RequestBody PeopleRequests.StepBody b) { return training.step(id, competency, b); }
    @PostMapping("/employees/{id}/training/{competency}/authorise") public TrainingRecord authorise(@PathVariable String id, @PathVariable String competency) { return training.authorise(id, competency); }
    @PostMapping("/employees/{id}/training/{competency}/revoke") public TrainingRecord revoke(@PathVariable String id, @PathVariable String competency, @RequestBody(required = false) PeopleRequests.ReasonBody b) { return training.revoke(id, competency, b); }
    @GetMapping("/training/sessions") public List<TrainingSession> sessions() { return training.sessions(); }
    @PostMapping("/training/sessions") public TrainingSession createSession(@RequestBody PeopleRequests.SessionBody b) { return training.createSession(b); }
    @PostMapping("/training/sessions/{id}/attendance") public TrainingSession sessionAttendance(@PathVariable String id, @RequestBody PeopleRequests.SessionAttendanceBody b) { return training.sessionAttendance(id, b); }
    @GetMapping("/training/needs") public List<TrainingService.TrainingNeed> needs(@RequestParam(required = false) String officeId) { return training.needs(officeId); }

    // ---- E ----
    @GetMapping("/probations") public List<Probation> probations(@RequestParam(required = false) String officeId) { return probation.list(officeId); }
    @PutMapping("/employees/{id}/probation/targets") public Probation targets(@PathVariable String id, @RequestBody PeopleRequests.TargetsBody b) { return probation.targets(id, b); }
    @PostMapping("/employees/{id}/probation/check-ins") public Probation checkIn(@PathVariable String id, @RequestBody PeopleRequests.CheckInBody b) { return probation.checkIn(id, b); }
    @PostMapping("/employees/{id}/probation/decision") public Probation decide(@PathVariable String id, @RequestBody PeopleRequests.ProbationDecisionBody b) { return probation.decide(id, b); }

    // ---- F ----
    @GetMapping("/attendance") public List<AttendanceRow> attendance(@RequestParam(required = false) String date, @RequestParam(required = false) String officeId) { return attendance.day(date, officeId); }
    @GetMapping("/attendance/range") public List<AttendanceRow> attendanceRange(@RequestParam String from, @RequestParam String to, @RequestParam(required = false) String employeeId) { return attendance.range(from, to, employeeId); }
    @PutMapping("/attendance/{employeeId}/{date}") public AttendanceRow correct(@PathVariable String employeeId, @PathVariable String date, @RequestBody PeopleRequests.AttendanceFix b) { return attendance.correct(employeeId, date, b); }

    // ---- G ----
    @GetMapping("/leave") public List<LeaveRequest> leave(@RequestParam(required = false) String status, @RequestParam(required = false) String officeId,
                                                         @RequestParam(required = false) String from, @RequestParam(required = false) String to) { return leave.list(status, officeId, from, to); }
    @PostMapping("/leave") public LeaveRequest recordLeave(@RequestBody PeopleRequests.LeaveBody b) { return leave.record(b); }
    @PostMapping("/leave/{id}/decision") public LeaveRequest decideLeave(@PathVariable String id, @RequestBody PeopleRequests.DecisionBody b) { return leave.decide(id, b); }
    @PostMapping("/leave/{id}/cancel") public LeaveRequest cancelLeave(@PathVariable String id, @RequestBody PeopleRequests.ReasonBody b) { return leave.cancel(id, b); }

    // ---- H ----
    @GetMapping("/reviews") public List<Review> reviews(@RequestParam(required = false) String period, @RequestParam(required = false) String officeId, @RequestParam(required = false) String role) { return performance.list(period, officeId, role); }
    @PostMapping("/reviews") public Review startReview(@RequestBody PeopleRequests.ReviewStart b) { return performance.start(b); }
    @PutMapping("/reviews/{id}") public Review updateReview(@PathVariable String id, @RequestBody PeopleRequests.ReviewUpdate b) { return performance.update(id, b); }
    @GetMapping("/recognitions") public List<Recognition> recognitions() { return performance.recognitions(); }
    @PostMapping("/recognitions") public Recognition recognise(@RequestBody PeopleRequests.RecognitionBody b) { return performance.recognise(b); }
    @GetMapping("/kpi-plans") public List<KpiPlan> kpiPlans(@RequestParam(required = false) String officeId, @RequestParam(required = false) String period, @RequestParam(required = false) String employeeId) { return performance.plans(officeId, period, employeeId); }
    @PostMapping("/kpi-plans") public KpiPlan agreeKpis(@RequestBody PeopleRequests.KpiBody b) { return performance.agree(b); }

    // ---- I ----
    @GetMapping("/cases") public List<HrCase> cases(@RequestParam(required = false) String kind, @RequestParam(required = false) String status, @RequestParam(required = false) String officeId) { return cases.list(kind, status, officeId); }
    @GetMapping("/cases/{id}") public HrCase hrCase(@PathVariable String id) { return cases.get(id); }
    @PostMapping("/cases") public HrCase openCase(@RequestBody PeopleRequests.CaseBody b) { return cases.open(b); }
    @PostMapping("/cases/{id}/notes") public HrCase note(@PathVariable String id, @RequestBody PeopleRequests.NoteBody b) { return cases.note(id, b); }
    @PostMapping("/cases/{id}/response") public HrCase response(@PathVariable String id, @RequestBody PeopleRequests.ResponseBody b) { return cases.response(id, b); }
    @PostMapping("/cases/{id}/checkpoints/{index}") public HrCase checkpoint(@PathVariable String id, @PathVariable int index, @RequestBody PeopleRequests.CheckpointResult b) { return cases.checkpoint(id, index, b); }
    @PostMapping("/cases/{id}/decision") public HrCase decideCase(@PathVariable String id, @RequestBody PeopleRequests.CaseDecision b) { return cases.decide(id, b); }
    @PostMapping("/cases/{id}/status") public HrCase caseStatus(@PathVariable String id, @RequestBody PeopleRequests.CaseStatus b) { return cases.status(id, b); }

    // ---- J ----
    @GetMapping("/movements") public List<Movement> movements(@RequestParam(required = false) String status, @RequestParam(required = false) String officeId) { return moves.list(status, officeId); }
    @PostMapping("/movements") public Movement propose(@RequestBody PeopleRequests.MoveBody b) { return moves.propose(b); }
    @PostMapping("/movements/{id}/decision") public Movement decideMove(@PathVariable String id, @RequestBody PeopleRequests.DecisionBody b) { return moves.decide(id, b); }
    @PostMapping("/movements/{id}/clearance") public Movement moveClearance(@PathVariable String id, @RequestBody PeopleRequests.ClearanceBody b) { return moves.clearance(id, b); }
    @PostMapping("/movements/{id}/complete") public Movement complete(@PathVariable String id, @RequestBody PeopleRequests.HandoverBody b) { return moves.complete(id, b); }
    @PostMapping("/movements/{id}/orientation") public Movement orientation(@PathVariable String id, @RequestBody PeopleRequests.OrientationBody b) { return moves.orientation(id, b); }
    @GetMapping("/exits") public List<Exit> exits(@RequestParam(required = false) String status, @RequestParam(required = false) String officeId) { return exits.list(status, officeId); }
    @PostMapping("/exits") public Exit startExit(@RequestBody PeopleRequests.ExitBody b) { return exits.create(b); }
    @PutMapping("/exits/{id}") public Exit updateExit(@PathVariable String id, @RequestBody PeopleRequests.ExitUpdate b) { return exits.update(id, b); }
    @PostMapping("/exits/{id}/clearance") public Exit exitClearance(@PathVariable String id, @RequestBody PeopleRequests.ClearanceBody b) { return exits.clearance(id, b); }
    @PostMapping("/exits/{id}/remove-access") public Exit removeAccess(@PathVariable String id) { return exits.removeAccess(id); }
    @PostMapping("/exits/{id}/close") public Exit closeExit(@PathVariable String id) { return exits.close(id); }

    // ---- K ----
    @GetMapping("/critical-roles") public List<CriticalRole> criticalRoles(@RequestParam(required = false) String officeId) { return succession.list(officeId); }
    @PostMapping("/critical-roles") public CriticalRole createRole(@RequestBody PeopleRequests.CriticalRoleBody b) { return succession.create(b); }
    @PutMapping("/critical-roles/{id}") public CriticalRole updateRole(@PathVariable String id, @RequestBody PeopleRequests.CriticalRoleBody b) { return succession.update(id, b); }
    @PostMapping("/critical-roles/{id}/review") public CriticalRole reviewRole(@PathVariable String id) { return succession.review(id); }
    @PostMapping("/critical-roles/{id}/test") public CriticalRole testRole(@PathVariable String id, @RequestBody PeopleRequests.BackupTestBody b) { return succession.test(id, b); }
    @GetMapping("/overview") public Map<String, Object> overview(@RequestParam(required = false) String officeId) { return overview.overview(officeId); }
    @GetMapping("/payroll-input") public List<Map<String, Object>> payrollInput(@RequestParam(required = false) String month, @RequestParam(required = false) String officeId) { return overview.payrollInput(month, officeId); }
    @PostMapping("/payroll-input/{month}/close") public PayrollMonth closeMonth(@PathVariable String month) { return overview.closeMonth(month); }
    @PostMapping("/payroll-adjustments") public PayAdjustment addAdjustment(@RequestBody PeopleRequests.PayAdjustmentBody b) { return overview.addAdjustment(b); }
    @DeleteMapping("/payroll-adjustments/{id}") public PayAdjustment reverseAdjustment(@PathVariable String id) { return overview.reverseAdjustment(id); }
    @GetMapping("/retaliation-watch") public List<RetaliationWatch> watch(@RequestParam(required = false) String officeId, @RequestParam(required = false) String status) { return retaliation.list(officeId, status); }
    @PostMapping("/retaliation-watch/{id}") public RetaliationWatch reviewWatch(@PathVariable String id, @RequestBody PeopleRequests.WatchReview b) { return retaliation.review(id, b); }
}
