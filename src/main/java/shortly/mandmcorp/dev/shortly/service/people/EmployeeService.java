package shortly.mandmcorp.dev.shortly.service.people;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.people.*;
import shortly.mandmcorp.dev.shortly.service.storage.R2Service;

/** Parts B and C: rules, uploads, employees and personnel files (plus round-2 end assessment and archiving). */
@Service
@RequiredArgsConstructor
public class EmployeeService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final PeopleQueries queries;
    private final R2Service r2;

    // =================== Settings ===================

    public PeopleSettings settings() {
        return core.settings(access.self().companyId());
    }

    public PeopleSettings saveSettings(PeopleSettings body) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can change the HR rules.");
        if (body == null) throw PeopleAccess.badRequest("Send the HR rules.");
        Map<String, String> p = new LinkedHashMap<>();
        if (!"BLOCK".equals(body.getTrainingPolicy()) && !"WARN".equals(body.getTrainingPolicy())) p.put("trainingPolicy", "Choose BLOCK or WARN");
        if (body.getTrainingPassMark() == null || body.getTrainingPassMark() < 1 || body.getTrainingPassMark() > 100) p.put("trainingPassMark", "Enter a pass mark from 1 to 100");
        if (body.getRefresherMonths() == null || body.getRefresherMonths() < 1) p.put("refresherMonths", "Enter at least 1 month");
        if (body.getProbationMonths() == null || body.getProbationMonths() < 1) p.put("probationMonths", "Enter at least 1 month");
        if (body.getLateGraceMinutes() == null || body.getLateGraceMinutes() < 0) p.put("lateGraceMinutes", "Enter 0 or more minutes");
        if (!PeopleRules.isHHmm(body.getDefaultShiftStart())) p.put("defaultShiftStart", "Use HH:mm, for example 07:30");
        if (body.getAnnualLeaveDays() == null || body.getAnnualLeaveDays() < 0) p.put("annualLeaveDays", "Enter 0 or more days");
        if (body.getMaxCarryOverDays() == null || body.getMaxCarryOverDays() < 0) p.put("maxCarryOverDays", "Enter 0 or more days");
        if (body.getLeaveNoticeDays() == null || body.getLeaveNoticeDays() < 0) p.put("leaveNoticeDays", "Enter 0 or more days");
        if (body.getRecognitionMinScore() == null || body.getRecognitionMinScore() < 0 || body.getRecognitionMinScore() > 100) p.put("recognitionMinScore", "Enter a score from 0 to 100");
        if (body.getAbsenceAlertCount() == null || body.getAbsenceAlertCount() < 1) p.put("absenceAlertCount", "Enter at least 1");
        if (body.getLateAlertCount() == null || body.getLateAlertCount() < 1) p.put("lateAlertCount", "Enter at least 1");
        if (body.getRecordRetentionYears() == null || body.getRecordRetentionYears() < 1) p.put("recordRetentionYears", "Enter at least 1 year");
        if (body.getPublicHolidays() != null) for (String h : body.getPublicHolidays()) {
            if (PeopleRules.parseDate(h) == null) { p.put("publicHolidays", "Dates must be yyyy-mm-dd: " + h); break; }
        }
        PeopleAccess.checkFields(p);
        String cardProblem = PeopleRules.scorecardProblem(body.getScorecards());
        if (cardProblem != null) throw PeopleAccess.badRequest(cardProblem);

        PeopleSettings old = core.settings(c.companyId());
        List<PeopleSettings.Scorecard> history = new ArrayList<>(old.getScorecardHistory());
        List<PeopleSettings.Scorecard> cards = body.getScorecards() == null || body.getScorecards().isEmpty() ? old.getScorecards() : body.getScorecards();
        for (PeopleSettings.Scorecard card : cards) {
            PeopleSettings.Scorecard prev = core.scorecard(old, card.getRole());
            if (prev == null) {
                card.setVersion(1);
                card.setApprovedAt(System.currentTimeMillis());
                card.setProposed(false);
            } else if (!sameDimensions(prev, card)) {
                history.add(prev);
                card.setVersion((prev.getVersion() == null ? 1 : prev.getVersion()) + 1);
                card.setApprovedAt(System.currentTimeMillis());
                card.setProposed(false);
            } else {
                card.setVersion(prev.getVersion());
                card.setApprovedAt(prev.getApprovedAt());
                card.setProposed(card.getProposed() != null ? card.getProposed() : prev.getProposed());
            }
        }
        body.setScorecards(new ArrayList<>(cards));
        body.setScorecardHistory(history);
        body.setId(PeopleCore.key(c.companyId()));
        body.setSaved(true);
        body.setUpdatedAt(System.currentTimeMillis());
        body.setUpdatedByName(c.name());
        return mongo.save(body);
    }

    private static boolean sameDimensions(PeopleSettings.Scorecard a, PeopleSettings.Scorecard b) {
        if (a.getDimensions() == null || b.getDimensions() == null || a.getDimensions().size() != b.getDimensions().size()) return false;
        for (int i = 0; i < a.getDimensions().size(); i++) {
            PeopleSettings.Dimension x = a.getDimensions().get(i), y = b.getDimensions().get(i);
            if (!Objects.equals(x.getKey(), y.getKey()) || !Objects.equals(x.getLabel(), y.getLabel()) || !Objects.equals(x.getWeight(), y.getWeight())) return false;
        }
        return true;
    }

    // =================== Uploads ===================

    private static final Map<String, String> EXT = Map.of("image/jpeg", "jpg", "image/jpg", "jpg", "image/png", "png",
            "image/webp", "webp", "image/heic", "heic", "image/heif", "heic", "application/pdf", "pdf");

    public Map<String, String> upload(MultipartFile file) {
        PeopleAccess.Caller c = access.self();
        if (file == null || file.isEmpty()) throw PeopleAccess.bad("file", "Choose a file to upload");
        if (file.getSize() > 10L * 1024 * 1024) throw PeopleAccess.bad("file", "The file is larger than 10 MB");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        String ext = EXT.get(type);
        if (ext == null) {
            String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
            if (name.endsWith(".pdf")) { ext = "pdf"; type = "application/pdf"; }
            else if (name.endsWith(".jpg") || name.endsWith(".jpeg")) { ext = "jpg"; type = "image/jpeg"; }
            else if (name.endsWith(".png")) { ext = "png"; type = "image/png"; }
        }
        if (ext == null) throw PeopleAccess.bad("file", "Upload a photo or a PDF");
        try {
            return Map.of("url", r2.upload(file.getBytes(), "people/" + PeopleCore.key(c.companyId()) + "/" + UUID.randomUUID() + "." + ext, type));
        } catch (IOException e) {
            throw PeopleAccess.bad("file", "The file couldn't be read; try again");
        }
    }

    // =================== Employees ===================

    public List<Employee> list(String officeId, String status, String role, String q, boolean includeSeparated, boolean includeArchived) {
        PeopleAccess.Caller c = access.staff();
        core.syncUsers(c.companyId());
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        if (status != null && !status.isBlank()) cr.and("status").is(status);
        else if (!includeSeparated) cr.and("status").nin("SEPARATED", "ARCHIVED");
        else if (!includeArchived) cr.and("status").ne("ARCHIVED");
        if (role != null && !role.isBlank()) cr.and("role").is(role);
        Query query = new Query(cr);
        if (q != null && !q.isBlank()) {
            Pattern p = Pattern.compile(Pattern.quote(q.trim()), Pattern.CASE_INSENSITIVE);
            query.addCriteria(new Criteria().orOperator(Criteria.where("name").regex(p), Criteria.where("staffNo").regex(p),
                    Criteria.where("phoneNumber").regex(p), Criteria.where("jobTitle").regex(p)));
        }
        List<Employee> out = mongo.find(query.with(Sort.by("name")), Employee.class);
        out.forEach(e -> core.present(e, c.isAdmin()));
        return out;
    }

    public Employee visible(PeopleAccess.Caller c, String id) {
        Employee e = core.employee(id);
        access.requireVisible(c, e);
        return e;
    }

    public Employee create(PeopleRequests.EmployeeInput in) {
        PeopleAccess.Caller c = access.staff();
        if (in == null) throw PeopleAccess.badRequest("Send the staff details.");
        String officeId = c.isAdmin() ? in.getOfficeId() : (in.getOfficeId() == null ? c.officeId() : in.getOfficeId());
        if (c.isManager() && !Objects.equals(officeId, c.officeId())) throw PeopleAccess.forbidden("You can only add staff to your own station.");
        if (c.isManager() && (in.getMonthlySalary() != null || in.getAllowances() != null)) throw PeopleAccess.forbidden("Only HQ can set pay.");
        Map<String, String> p = new LinkedHashMap<>();
        if (PeopleRules.blank(in.getName())) p.put("name", "Enter the name");
        String phone = in.getPhoneNumber() == null ? null : in.getPhoneNumber().replaceAll("[\\s-]", "");
        if (!PeopleRules.isPhone(phone)) p.put("phoneNumber", "Enter a 10-digit number starting with 0");
        else if (mongo.exists(new Query(PeopleAccess.company(c).and("phoneNumber").is(phone).and("status").nin("SEPARATED", "ARCHIVED")), Employee.class)) {
            p.put("phoneNumber", "Another staff member already has this number");
        }
        if (in.getRole() == null || !PeopleRules.ROLES.contains(in.getRole())) p.put("role", "Choose the role");
        if (PeopleRules.blank(officeId)) p.put("officeId", "Choose the station");
        LocalDate start = PeopleRules.parseDate(in.getStartDate());
        if (start == null) p.put("startDate", "Choose the start date");
        String type = in.getEmploymentType() == null ? "PERMANENT" : in.getEmploymentType();
        if (!PeopleRules.EMPLOYMENT_TYPES.contains(type)) p.put("employmentType", "Choose the employment type");
        LocalDate end = PeopleRules.parseDate(in.getEndDate());
        if (PeopleRules.END_DATE_TYPES.contains(type)) {
            if (end == null) p.put("endDate", "This employment type needs an end date");
            else if (start != null && !end.isAfter(start)) p.put("endDate", "The end date must be after the start date");
        }
        if (PeopleRules.DEVELOPMENTAL_TYPES.contains(type)) {
            if (PeopleRules.blank(in.getSupervisorId())) p.put("supervisorId", "Name the supervisor (HR-023)");
            if (PeopleRules.blank(in.getObjectives())) p.put("objectives", "Write the learning and performance objectives");
        }
        if (in.getShiftStart() != null && !in.getShiftStart().isBlank() && !PeopleRules.isHHmm(in.getShiftStart())) p.put("shiftStart", "Use HH:mm");
        PeopleAccess.checkFields(p);
        Office office = core.office(officeId);
        if (office == null || !Objects.equals(office.getCompanyId(), c.companyId())) throw PeopleAccess.bad("officeId", "Station not found");
        Employee supervisor = in.getSupervisorId() == null ? null : core.employee(in.getSupervisorId());
        PeopleSettings s = core.settings(c.companyId());
        long now = System.currentTimeMillis();
        Employee e = Employee.builder()
                .companyId(c.companyId())
                .staffNo(core.nextStaffNo(c.companyId()))
                .name(in.getName().trim())
                .phoneNumber(phone)
                .email(in.getEmail())
                .role(in.getRole())
                .jobTitle(PeopleRules.blank(in.getJobTitle()) ? PeopleCore.defaultTitle(in.getRole()) : in.getJobTitle().trim())
                .officeId(officeId)
                .officeName(office.getName())
                .employmentType(type)
                .status(start.isAfter(PeopleRules.today()) ? "PRE_START" : "ONBOARDING")
                .startDate(start.toString())
                .endDate(end == null ? null : end.toString())
                .supervisorId(supervisor == null ? null : supervisor.getId())
                .supervisorName(supervisor == null ? null : supervisor.getName())
                .shiftStart(PeopleRules.blank(in.getShiftStart()) ? PeopleRules.defaultShift(in.getRole(), s.getDefaultShiftStart()) : in.getShiftStart())
                .emergencyContact(in.getEmergencyContact())
                .monthlySalary(in.getMonthlySalary())
                .allowances(in.getAllowances())
                .objectives(in.getObjectives())
                .accessActive(false)
                .createdAt(now)
                .updatedAt(now)
                .build();
        e = mongo.insert(e);
        core.timeline(e, "Staff file opened (" + e.getRole() + ", " + office.getName() + ")", c.name());
        if (!PeopleRules.DEVELOPMENTAL_TYPES.contains(type)) {
            mongo.insert(Probation.builder().companyId(c.companyId()).employeeId(e.getId()).officeId(officeId)
                    .startOn(start.toString()).endOn(start.plusMonths(s.getProbationMonths()).toString()).build());
        }
        if (in.getMonthlySalary() != null) {
            mongo.insert(SalaryChange.builder().companyId(c.companyId()).employeeId(e.getId()).at(now).effectiveOn(start.toString())
                    .from(null).to(in.getMonthlySalary()).allowancesFrom(null).allowancesTo(in.getAllowances())
                    .reason("Starting salary").approvedByName(c.name()).build());
        }
        if (Boolean.TRUE.equals(in.getCreateAccess())) {
            core.createOrActivateLogin(e);
            e.getOnboarding().put("access", new Employee.Stamp(now, c.name()));
            core.save(e);
            core.timeline(e, "ParcelFlow login created", c.name());
        }
        return core.present(e, c.isAdmin());
    }

    public record EmployeeDetail(Employee employee, List<FileDoc> documents, List<TrainingRecord> training, Probation probation,
                                 List<AttendanceRow> attendance, List<LeaveRequest> leave, PeopleQueries.LeaveBalance leaveBalance,
                                 List<Review> reviews, List<HrCase> cases, List<Movement> movements, Exit exit,
                                 List<SalaryChange> salaryHistory, Accountability accountability, List<TimelineEntry> timeline,
                                 List<KpiPlan> kpiPlans) {}

    public EmployeeDetail detail(String id) {
        PeopleAccess.Caller c = access.staff();
        Employee e = visible(c, id);
        if ("ARCHIVED".equals(e.getStatus()) && !c.isAdmin()) throw PeopleAccess.notFound("Staff member not found");
        Query byEmp = new Query(Criteria.where("employeeId").is(e.getId()));
        LocalDate today = PeopleRules.today();
        List<TrainingRecord> training = mongo.find(byEmp, TrainingRecord.class);
        training.forEach(r -> r.setState(PeopleRules.trainingState(r, today)));
        Criteria caseCr = Criteria.where("employeeId").is(e.getId());
        if (!c.isAdmin()) caseCr.and("routedTo").ne("HQ");
        List<Review> reviews = mongo.find(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "createdAt")), Review.class);
        reviews.forEach(r -> r.setTotal(PeopleRules.total(r)));
        return new EmployeeDetail(core.present(e, c.isAdmin()),
                mongo.find(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "at")), FileDoc.class),
                training,
                core.probation(e.getId()),
                queries.attendance(e.getId(), today.minusDays(29), today),
                mongo.find(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "from")), LeaveRequest.class),
                queries.leaveBalance(e, core.settings(c.companyId())),
                reviews,
                mongo.find(new Query(caseCr).with(Sort.by(Sort.Direction.DESC, "openedAt")), HrCase.class),
                mongo.find(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "proposedAt")), Movement.class),
                mongo.findOne(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "createdAt")), Exit.class),
                c.isAdmin() ? mongo.find(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "at")), SalaryChange.class) : null,
                queries.accountability(e),
                core.timeline(e.getId()),
                mongo.find(Query.of(byEmp).with(Sort.by(Sort.Direction.DESC, "period")), KpiPlan.class));
    }

    public Employee update(String id, PeopleRequests.EmployeeInput in) {
        PeopleAccess.Caller c = access.staff();
        Employee e = visible(c, id);
        PeopleAccess.requireWritable(e);
        if (in == null) return core.present(e, c.isAdmin());
        if (in.getMonthlySalary() != null || in.getAllowances() != null) throw PeopleAccess.badRequest("Change pay with a salary change.");
        if (in.getRole() != null && !in.getRole().equals(e.getRole())) throw PeopleAccess.badRequest("A role change goes through Moves.");
        if (in.getOfficeId() != null && !in.getOfficeId().equals(e.getOfficeId())) {
            throw PeopleAccess.badRequest(c.isManager() ? "A different station is a transfer; use Moves." : "A station change goes through Moves.");
        }
        if (in.getEndAssessment() != null) throw PeopleAccess.badRequest("Record the end-of-assignment assessment with its own form.");
        if (in.getStatus() != null && !Objects.equals(in.getStatus(), e.getStatus())) throw PeopleAccess.badRequest("Change the status with a status change.");
        Map<String, String> p = new LinkedHashMap<>();
        if (in.getName() != null && in.getName().isBlank()) p.put("name", "Enter the name");
        String phone = in.getPhoneNumber() == null ? null : in.getPhoneNumber().replaceAll("[\\s-]", "");
        if (phone != null && !phone.equals(e.getPhoneNumber())) {
            if (!PeopleRules.isPhone(phone)) p.put("phoneNumber", "Enter a 10-digit number starting with 0");
            else if (mongo.exists(new Query(PeopleAccess.company(c).and("phoneNumber").is(phone).and("_id").ne(e.getId())
                    .and("status").nin("SEPARATED", "ARCHIVED")), Employee.class)) p.put("phoneNumber", "Another staff member already has this number");
        }
        if (in.getShiftStart() != null && !in.getShiftStart().isBlank() && !PeopleRules.isHHmm(in.getShiftStart())) p.put("shiftStart", "Use HH:mm");
        LocalDate end = in.getEndDate() == null ? null : PeopleRules.parseDate(in.getEndDate());
        if (in.getEndDate() != null && !in.getEndDate().isBlank() && end == null) p.put("endDate", "Use yyyy-mm-dd");
        else if (end != null && !end.isAfter(PeopleRules.parseDate(e.getStartDate()))) p.put("endDate", "The end date must be after the start date");
        PeopleAccess.checkFields(p);
        List<String> changed = new ArrayList<>();
        if (in.getName() != null && !in.getName().trim().equals(e.getName())) { e.setName(in.getName().trim()); changed.add("name"); }
        if (phone != null && !phone.equals(e.getPhoneNumber())) { e.setPhoneNumber(phone); changed.add("phone"); }
        if (in.getEmail() != null) { e.setEmail(in.getEmail()); changed.add("email"); }
        if (in.getJobTitle() != null) { e.setJobTitle(in.getJobTitle().trim()); changed.add("job title"); }
        if (in.getShiftStart() != null) { e.setShiftStart(in.getShiftStart().isBlank() ? null : in.getShiftStart()); changed.add("shift"); }
        if (in.getEmergencyContact() != null) { e.setEmergencyContact(in.getEmergencyContact()); changed.add("emergency contact"); }
        if (in.getEndDate() != null) { e.setEndDate(end == null ? null : end.toString()); changed.add("end date"); }
        if (in.getObjectives() != null) { e.setObjectives(in.getObjectives()); changed.add("objectives"); }
        if (in.getSupervisorId() != null) {
            Employee sup = in.getSupervisorId().isBlank() ? null : core.employee(in.getSupervisorId());
            if (sup != null && !Objects.equals(sup.getCompanyId(), c.companyId())) throw PeopleAccess.bad("supervisorId", "Supervisor not found");
            e.setSupervisorId(sup == null ? null : sup.getId());
            e.setSupervisorName(sup == null ? null : sup.getName());
            changed.add("supervisor");
        }
        core.save(e);
        if (!changed.isEmpty()) core.timeline(e, "Details updated: " + String.join(", ", changed), c.name());
        return core.present(e, c.isAdmin());
    }

    public Employee salary(String id, PeopleRequests.SalaryBody b) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can change pay.");
        Employee e = visible(c, id);
        PeopleAccess.requireWritable(e);
        Map<String, String> p = new LinkedHashMap<>();
        if (b == null || b.getMonthlySalary() == null || b.getMonthlySalary() < 0) p.put("monthlySalary", "Enter the monthly salary");
        if (b != null && b.getAllowances() != null && b.getAllowances() < 0) p.put("allowances", "Enter 0 or more");
        if (b == null || PeopleRules.parseDate(b.getEffectiveOn()) == null) p.put("effectiveOn", "Choose the date it takes effect");
        if (b == null || PeopleRules.blank(b.getReason())) p.put("reason", "Give the reason for the change");
        PeopleAccess.checkFields(p);
        mongo.insert(SalaryChange.builder().companyId(e.getCompanyId()).employeeId(e.getId()).at(System.currentTimeMillis())
                .effectiveOn(b.getEffectiveOn()).from(e.getMonthlySalary()).to(b.getMonthlySalary())
                .allowancesFrom(e.getAllowances()).allowancesTo(b.getAllowances() != null ? b.getAllowances() : e.getAllowances())
                .reason(b.getReason().trim()).approvedByName(c.name()).build());
        e.setMonthlySalary(b.getMonthlySalary());
        if (b.getAllowances() != null) e.setAllowances(b.getAllowances());
        core.save(e);
        core.timeline(e, "Pay changed from " + b.getEffectiveOn() + ": " + b.getReason().trim(), c.name());
        return core.present(e, true);
    }

    public Employee status(String id, PeopleRequests.StatusBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = visible(c, id);
        PeopleAccess.requireWritable(e);
        if (b == null || b.getStatus() == null || !PeopleRules.STATUSES.contains(b.getStatus())) throw PeopleAccess.bad("status", "Choose the status");
        if (PeopleRules.blank(b.getReason())) throw PeopleAccess.bad("reason", "Give the reason");
        if (Set.of("NOTICE", "EXIT_CLEARANCE", "SEPARATED", "ARCHIVED").contains(b.getStatus())) throw PeopleAccess.badRequest("Use Exits.");
        if ("SUSPENDED".equals(b.getStatus())) access.requireAdmin(c, "Only HQ can suspend.");
        String from = e.getStatus();
        if (Set.of("ON_LEAVE", "SUSPENDED").contains(b.getStatus()) && !Set.of("ON_LEAVE", "SUSPENDED").contains(from)) e.setPreviousStatus(from);
        e.setStatus(b.getStatus());
        core.save(e);
        core.timeline(e, "Status " + from + " → " + b.getStatus() + ": " + b.getReason().trim(), c.name());
        return core.present(e, c.isAdmin());
    }

    public Employee onboarding(String id, PeopleRequests.OnboardingBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = visible(c, id);
        PeopleAccess.requireWritable(e);
        if (b == null || !PeopleRules.ONBOARDING_ITEMS.contains(b.getKey())) throw PeopleAccess.bad("key", "Unknown onboarding item");
        boolean done = !Boolean.FALSE.equals(b.getDone());
        if (done) {
            if ("policy_ack".equals(b.getKey()) && !core.currentDocTypes(e.getId(), PeopleRules.today()).contains("POLICY_ACK")) {
                throw PeopleAccess.badRequest("Upload the signed policy acknowledgement (POLICY_ACK) first.");
            }
            if ("access".equals(b.getKey())) core.createOrActivateLogin(e);
            e.getOnboarding().put(b.getKey(), new Employee.Stamp(System.currentTimeMillis(), c.name()));
        } else {
            e.getOnboarding().remove(b.getKey());
        }
        core.timeline(e, "Onboarding: " + b.getKey().replace('_', ' ') + (done ? " done" : " undone"), c.name());
        if (e.getOnboarding().keySet().containsAll(PeopleRules.ONBOARDING_ITEMS) && Set.of("ONBOARDING", "PRE_START").contains(e.getStatus())) {
            String next = PeopleRules.DEVELOPMENTAL_TYPES.contains(e.getEmploymentType()) ? "CONFIRMED" : "PROBATION";
            e.setStatus(next);
            core.timeline(e, "Onboarding complete; now " + next.toLowerCase(), c.name());
        }
        core.save(e);
        return core.present(e, c.isAdmin());
    }

    public FileDoc addDocument(String id, PeopleRequests.DocumentBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = visible(c, id);
        PeopleAccess.requireWritable(e);
        if (b == null || b.getType() == null || !PeopleRules.DOC_TYPES.contains(b.getType())) throw PeopleAccess.bad("type", "Choose the document type");
        if (PeopleRules.blank(b.getUrl()) && PeopleRules.blank(b.getNumber())) throw PeopleAccess.bad("url", "Upload the document or enter its number");
        if (b.getExpiresOn() != null && !b.getExpiresOn().isBlank() && PeopleRules.parseDate(b.getExpiresOn()) == null) throw PeopleAccess.bad("expiresOn", "Use yyyy-mm-dd");
        FileDoc d = mongo.insert(FileDoc.builder().companyId(e.getCompanyId()).employeeId(e.getId()).type(b.getType()).url(b.getUrl())
                .number(b.getNumber()).expiresOn(PeopleRules.blank(b.getExpiresOn()) ? null : b.getExpiresOn())
                .at(System.currentTimeMillis()).byName(c.name()).build());
        mongo.updateMulti(new Query(Criteria.where("employeeId").is(e.getId()).and("type").is(b.getType()).and("_id").ne(d.getId())
                .and("replacedById").is(null)), new org.springframework.data.mongodb.core.query.Update().set("replacedById", d.getId()), FileDoc.class);
        core.timeline(e, "Document added: " + b.getType().replace('_', ' ').toLowerCase(), c.name());
        return d;
    }

    // =================== Round 2 ===================

    public Employee endAssessment(String id, PeopleRequests.EndAssessmentBody b) {
        PeopleAccess.Caller c = access.staff();
        Employee e = visible(c, id);
        PeopleAccess.requireWritable(e);
        if (!PeopleRules.DEVELOPMENTAL_TYPES.contains(e.getEmploymentType())) {
            throw PeopleAccess.badRequest("The end-of-assignment assessment is for interns, national service and temporary staff.");
        }
        PeopleAccess.checkFields(PeopleRules.endAssessmentProblems(b == null ? null : b.getOutcome(), b == null ? null : b.getObjectivesMet(),
                b == null ? null : b.getNote(), e.getObjectives()));
        e.setEndAssessment(Employee.EndAssessment.builder().outcome(b.getOutcome()).objectivesMet(b.getObjectivesMet())
                .note(b.getNote().trim()).at(System.currentTimeMillis()).byName(c.name()).build());
        core.save(e);
        core.timeline(e, "End-of-assignment assessment: " + b.getOutcome().toLowerCase().replace('_', ' '), c.name());
        return core.present(e, c.isAdmin());
    }

    public Employee archive(String id) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can archive a file.");
        Employee e = visible(c, id);
        Exit exit = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("status").is("CLOSED"))
                .with(Sort.by(Sort.Direction.DESC, "closedAt")), Exit.class);
        if (!"SEPARATED".equals(e.getStatus()) || exit == null) throw PeopleAccess.badRequest("Only separated staff whose exit is closed can be archived.");
        PeopleSettings s = core.settings(c.companyId());
        e.setStatus("ARCHIVED");
        core.save(e);
        LocalDate until = PeopleRules.parseDate(exit.getFinalDay()).plusYears(s.getRecordRetentionYears());
        core.timeline(e, "File archived; keep until " + until, c.name());
        return core.present(e, true);
    }

    public record RetentionRow(String employeeId, String staffNo, String name, @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") String finalDay, @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") String keepUntil) {}

    /** Archived files past retention, for HQ to approve disposal. Nothing is deleted automatically. */
    public List<RetentionRow> retentionDue(String companyId) {
        PeopleSettings s = core.settings(companyId);
        LocalDate today = PeopleRules.today();
        List<RetentionRow> out = new ArrayList<>();
        for (Employee e : mongo.find(new Query(Criteria.where("companyId").is(companyId).and("status").is("ARCHIVED")), Employee.class)) {
            Exit x = mongo.findOne(new Query(Criteria.where("employeeId").is(e.getId()).and("status").is("CLOSED")), Exit.class);
            LocalDate fd = x == null ? null : PeopleRules.parseDate(x.getFinalDay());
            if (fd == null) continue;
            LocalDate until = fd.plusYears(s.getRecordRetentionYears());
            if (!until.isAfter(today)) out.add(new RetentionRow(e.getId(), e.getStaffNo(), e.getName(), x.getFinalDay(), until.toString()));
        }
        return out;
    }

    public List<RetentionRow> retentionDue() {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can see files due for disposal.");
        return retentionDue(c.companyId());
    }

    /** Secure disposal of an archived file past retention: removes the personal records and keeps a tombstone. */
    public Disposal dispose(String id) {
        PeopleAccess.Caller c = access.staff();
        access.requireAdmin(c, "Only HQ can approve disposal.");
        Employee e = visible(c, id);
        RetentionRow due = retentionDue(c.companyId()).stream().filter(r -> r.employeeId().equals(e.getId())).findFirst()
                .orElseThrow(() -> PeopleAccess.badRequest("This file isn't archived or is still inside its retention period."));
        Disposal d = mongo.insert(Disposal.builder().companyId(c.companyId()).employeeId(e.getId()).staffNo(e.getStaffNo()).name(e.getName())
                .startDate(e.getStartDate()).finalDay(due.finalDay()).disposedAt(System.currentTimeMillis()).approvedByName(c.name()).build());
        Query byEmp = new Query(Criteria.where("employeeId").is(e.getId()));
        for (Class<?> t : List.of(FileDoc.class, SalaryChange.class, TrainingRecord.class, Probation.class, AttendanceRow.class,
                AttendanceReport.class, LeaveRequest.class, Review.class, HrCase.class, Movement.class, Exit.class, KpiPlan.class,
                Recognition.class, PayAdjustment.class, TimelineEntry.class, RetaliationWatch.class)) {
            mongo.remove(byEmp, t);
        }
        mongo.remove(new Query(Criteria.where("_id").is(e.getId())), Employee.class);
        return d;
    }
}
