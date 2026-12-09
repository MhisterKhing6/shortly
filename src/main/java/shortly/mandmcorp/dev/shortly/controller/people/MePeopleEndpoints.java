package shortly.mandmcorp.dev.shortly.controller.people;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.*;
import shortly.mandmcorp.dev.shortly.service.people.*;

/** My HR: every staff member's own record, under their own API (<own API>/people/me). */
public abstract class MePeopleEndpoints {

    @Autowired protected OverviewService overview;
    @Autowired protected AttendanceService attendance;
    @Autowired protected LeaveService leave;
    @Autowired protected PerformanceService performance;
    @Autowired protected CaseService cases;
    @Autowired protected EmployeeService employees;

    @GetMapping public Map<String, Object> me() { return overview.me(); }
    @GetMapping("/settings") public PeopleSettings settings() { return employees.settings(); }
    @PostMapping("/clock-in") public AttendanceRow clockIn() { return attendance.meClockIn(); }
    @PostMapping("/clock-out") public AttendanceRow clockOut() { return attendance.meClockOut(); }
    @PostMapping("/leave") public LeaveRequest requestLeave(@RequestBody PeopleRequests.LeaveBody b) { return leave.request(b); }
    @PostMapping("/leave/{id}/cancel") public LeaveRequest cancelLeave(@PathVariable String id) { return leave.meCancel(id); }
    @PostMapping("/reviews/{id}/comment") public Review comment(@PathVariable String id, @RequestBody PeopleRequests.CommentBody b) { return performance.comment(id, b); }
    @PostMapping("/kpi-plans/{id}/acknowledge") public KpiPlan acknowledge(@PathVariable String id, @RequestBody(required = false) PeopleRequests.AckBody b) { return performance.acknowledge(id, b); }
    @PostMapping("/concerns") public HrCase concern(@RequestBody PeopleRequests.ConcernBody b) { return cases.concern(b); }
    @PostMapping("/cases/{id}/response") public HrCase respond(@PathVariable String id, @RequestBody PeopleRequests.ResponseBody b) { return cases.meResponse(id, b); }
    @PostMapping("/attendance/report") public AttendanceReport.View report(@RequestBody PeopleRequests.ReportBody b) { return attendance.report(b); }
    @DeleteMapping("/attendance/report/{date}") @ResponseStatus(HttpStatus.NO_CONTENT) public void withdraw(@PathVariable String date) { attendance.withdrawReport(date); }
    @PostMapping(value = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, String> upload(@RequestParam("file") MultipartFile file) { return employees.upload(file); }
}
