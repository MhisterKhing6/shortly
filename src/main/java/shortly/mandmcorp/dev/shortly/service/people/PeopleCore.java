package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.enums.UserStatusEnum;
import shortly.mandmcorp.dev.shortly.model.Counter;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Exit;
import shortly.mandmcorp.dev.shortly.model.people.FileDoc;
import shortly.mandmcorp.dev.shortly.model.people.HrCase;
import shortly.mandmcorp.dev.shortly.model.people.LeaveRequest;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;
import shortly.mandmcorp.dev.shortly.model.people.Probation;
import shortly.mandmcorp.dev.shortly.model.people.TimelineEntry;
import shortly.mandmcorp.dev.shortly.model.people.TrainingRecord;
import shortly.mandmcorp.dev.shortly.repository.OfficeRepository;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationInterface;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationRequestTemplate;
import shortly.mandmcorp.dev.shortly.service.notification.push.RiderNotifier;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/** Shared HR operations: settings, employees and their links to logins, timeline, notifications. */
@Service
@Slf4j
public class PeopleCore {

    private final MongoTemplate mongo;
    private final UserRepository userRepository;
    private final OfficeRepository officeRepository;
    private final NotificationInterface sms;
    private final RiderNotifier riderNotifier;

    public PeopleCore(MongoTemplate mongo, UserRepository userRepository, OfficeRepository officeRepository,
                      @Qualifier("smsNotification") NotificationInterface sms, RiderNotifier riderNotifier) {
        this.mongo = mongo;
        this.userRepository = userRepository;
        this.officeRepository = officeRepository;
        this.sms = sms;
        this.riderNotifier = riderNotifier;
    }

    public MongoTemplate mongo() { return mongo; }

    // ================= Settings =================

    public static String key(String companyId) {
        return companyId == null ? "default" : companyId;
    }

    public PeopleSettings settings(String companyId) {
        PeopleSettings s = mongo.findById(key(companyId), PeopleSettings.class);
        if (s == null) {
            s = PeopleSettings.builder().build();
            s.setId(key(companyId));
        }
        if (s.getScorecards() == null || s.getScorecards().isEmpty()) s.setScorecards(new ArrayList<>(PeopleRules.defaultScorecards()));
        return s;
    }

    public PeopleSettings.Scorecard scorecard(PeopleSettings s, String role) {
        return s.getScorecards().stream().filter(c -> Objects.equals(c.getRole(), role)).findFirst().orElse(null);
    }

    /** The scorecard version a review was scored with (current, or from the history). */
    public PeopleSettings.Scorecard scorecard(PeopleSettings s, String role, Integer version) {
        PeopleSettings.Scorecard cur = scorecard(s, role);
        if (cur != null && (version == null || Objects.equals(cur.getVersion(), version))) return cur;
        return s.getScorecardHistory().stream().filter(c -> Objects.equals(c.getRole(), role) && Objects.equals(c.getVersion(), version))
                .findFirst().orElse(cur);
    }

    // ================= Employees =================

    public Employee employee(String id) {
        return id == null ? null : mongo.findById(id, Employee.class);
    }

    public Employee save(Employee e) {
        e.setUpdatedAt(System.currentTimeMillis());
        return mongo.save(e);
    }

    public Office office(String id) {
        return id == null ? null : officeRepository.findById(id).orElse(null);
    }

    public String nextSeq(String name, String companyId) {
        Counter c = mongo.findAndModify(new Query(Criteria.where("_id").is("people_" + name + "_" + key(companyId))),
                new Update().inc("seq", 1), FindAndModifyOptions.options().upsert(true).returnNew(true), Counter.class);
        return String.valueOf(c == null ? 1 : c.getSeq());
    }

    public String nextStaffNo(String companyId) {
        return PeopleRules.staffNo(Long.parseLong(nextSeq("staff", companyId)));
    }

    /** HR role for a ParcelFlow role, or null for users who aren't staff. */
    public static String hrRole(UserRole r) {
        if (r == null) return null;
        return switch (r) {
            case RIDER -> "RIDER";
            case FRONTDESK -> "FRONTDESK";
            case MANAGER -> "MANAGER";
            case CALLCENTER -> "CALLER";
            case ADMIN, SUPERADMIN -> "ADMIN";
            default -> null;
        };
    }

    public static UserRole userRole(String hrRole) {
        return switch (hrRole) {
            case "RIDER" -> UserRole.RIDER;
            case "FRONTDESK" -> UserRole.FRONTDESK;
            case "MANAGER" -> UserRole.MANAGER;
            case "CALLER" -> UserRole.CALLCENTER;
            default -> UserRole.ADMIN;
        };
    }

    /** 0XXXXXXXXX form of a phone number (the HR file format). */
    public static String localPhone(String phone) {
        String p = PhoneNumberUtils.normalizeGhana(phone);
        if (p != null && p.startsWith("+233") && p.length() == 13) return "0" + p.substring(4);
        return phone;
    }

    public Employee byUserId(String userId) {
        return userId == null ? null : mongo.findOne(new Query(Criteria.where("userId").is(userId)), Employee.class);
    }

    /** The employee record of a login, created on first use for existing ParcelFlow users. Null for non-staff. */
    public Employee employeeForUser(User u) {
        if (u == null) return null;
        Employee e = byUserId(u.getUserId());
        if (e != null) return e;
        String role = hrRole(u.getRole());
        if (role == null) return null;
        String office = u.getOfficeIds() != null && !u.getOfficeIds().isEmpty() ? u.getOfficeIds().get(0) : u.getOfficeId();
        Office o = office(office);
        long now = System.currentTimeMillis();
        String start = u.getCreatedAt() != null ? java.time.Instant.ofEpochMilli(u.getCreatedAt()).atZone(PeopleRules.ZONE).toLocalDate().toString()
                : PeopleRules.today().toString();
        e = Employee.builder()
                .companyId(u.getCompanyId())
                .userId(u.getUserId())
                .staffNo(nextStaffNo(u.getCompanyId()))
                .name(u.getName())
                .phoneNumber(localPhone(u.getPhoneNumber()))
                .email(u.getEmail())
                .role(role)
                .jobTitle(defaultTitle(role))
                .officeId(office)
                .officeName(o == null ? null : o.getName())
                .employmentType("PERMANENT")
                .status(u.getStatus() == UserStatusEnum.ACTIVE ? "CONFIRMED" : "SEPARATED")
                .startDate(start)
                .accessActive(u.getStatus() == UserStatusEnum.ACTIVE)
                .createdAt(now)
                .updatedAt(now)
                .build();
        e.getOnboarding().put("access", new Employee.Stamp(now, "System"));
        try {
            e = mongo.insert(e);
            timeline(e, "Staff file created from the existing ParcelFlow login", "System");
        } catch (DuplicateKeyException dup) {
            e = byUserId(u.getUserId());
        }
        return e;
    }

    /** Creates employee records for every staff login of the company that has none (idempotent). */
    public int syncUsers(String companyId) {
        Set<String> linked = new HashSet<>();
        mongo.find(new Query(Criteria.where("companyId").is(companyId).and("userId").ne(null)), Employee.class)
                .forEach(e -> linked.add(e.getUserId()));
        int created = 0;
        for (UserRole r : List.of(UserRole.RIDER, UserRole.FRONTDESK, UserRole.MANAGER, UserRole.CALLCENTER, UserRole.ADMIN, UserRole.SUPERADMIN)) {
            for (User u : userRepository.findByRoleAndCompanyId(r, companyId)) {
                if (!linked.contains(u.getUserId()) && employeeForUser(u) != null) created++;
            }
        }
        return created;
    }

    static String defaultTitle(String role) {
        return switch (role) {
            case "RIDER" -> "Dispatch Rider";
            case "FRONTDESK" -> "Front Desk Officer";
            case "MANAGER" -> "Branch Manager";
            case "CALLER" -> "Call Centre Agent";
            default -> "HQ Staff";
        };
    }

    /** Switches the linked login's active flag. */
    public void setAccess(Employee e, boolean active) {
        e.setAccessActive(active);
        if (e.getUserId() == null) return;
        userRepository.findById(e.getUserId()).ifPresent(u -> {
            u.setStatus(active ? UserStatusEnum.ACTIVE : UserStatusEnum.INACTIVE);
            userRepository.save(u);
        });
    }

    /** Creates (or reactivates) the ParcelFlow login for an employee; texts the password for a new one. */
    public void createOrActivateLogin(Employee e) {
        if (e.getUserId() != null) {
            setAccess(e, true);
            return;
        }
        String phone = PhoneNumberUtils.normalizeGhana(e.getPhoneNumber());
        User existing = userRepository.findByPhoneNumber(phone);
        if (existing != null) {
            if (!Objects.equals(existing.getCompanyId(), e.getCompanyId())) throw PeopleAccess.conflict("Another account already uses " + e.getPhoneNumber() + ".");
            e.setUserId(existing.getUserId());
            setAccess(e, true);
            return;
        }
        String password = shortly.mandmcorp.dev.shortly.utils.OtpUtil.generateUserPassword();
        User u = User.builder()
                .name(e.getName())
                .phoneNumber(phone)
                .email(e.getEmail())
                .companyId(e.getCompanyId())
                .officeId(e.getOfficeId())
                .officeIds(new ArrayList<>(List.of(e.getOfficeId())))
                .role(userRole(e.getRole()))
                .status(UserStatusEnum.ACTIVE)
                .passwordHash(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password))
                .createdAt(System.currentTimeMillis())
                .build();
        u = userRepository.save(u);
        e.setUserId(u.getUserId());
        e.setAccessActive(true);
        smsTo(phone, shortly.mandmcorp.dev.shortly.utils.NotificationUtil.loginCredentials(password, phone, e.getName(), u.getRole().name()));
    }

    /** Moves the login to a new role and station (completed moves). */
    public void switchLogin(Employee e) {
        if (e.getUserId() == null) return;
        userRepository.findById(e.getUserId()).ifPresent(u -> {
            u.setRole(userRole(e.getRole()));
            u.setOfficeId(e.getOfficeId());
            u.setOfficeIds(new ArrayList<>(List.of(e.getOfficeId())));
            userRepository.save(u);
        });
    }

    // ================= Lookups =================

    public Map<String, TrainingRecord> training(String employeeId) {
        Map<String, TrainingRecord> out = new HashMap<>();
        mongo.find(new Query(Criteria.where("employeeId").is(employeeId)), TrainingRecord.class).forEach(r -> out.put(r.getCompetency(), r));
        return out;
    }

    public Map<String, Map<String, TrainingRecord>> training(List<String> employeeIds) {
        Map<String, Map<String, TrainingRecord>> out = new HashMap<>();
        mongo.find(new Query(Criteria.where("employeeId").in(employeeIds)), TrainingRecord.class)
                .forEach(r -> out.computeIfAbsent(r.getEmployeeId(), k -> new HashMap<>()).put(r.getCompetency(), r));
        return out;
    }

    /** APPROVED or TAKEN leave covering the day, or null. */
    public LeaveRequest leaveOn(String employeeId, LocalDate day) {
        String d = day.toString();
        return mongo.findOne(new Query(Criteria.where("employeeId").is(employeeId).and("status").in("APPROVED", "TAKEN")
                .and("from").lte(d).and("to").gte(d)), LeaveRequest.class);
    }

    public Exit openExit(String employeeId) {
        return mongo.findOne(new Query(Criteria.where("employeeId").is(employeeId).and("status").is("OPEN")), Exit.class);
    }

    public Probation probation(String employeeId) {
        return mongo.findOne(new Query(Criteria.where("employeeId").is(employeeId)), Probation.class);
    }

    public long openDisciplinary(String employeeId) {
        return mongo.count(new Query(Criteria.where("employeeId").is(employeeId).and("kind").is("DISCIPLINARY").and("status").ne("CLOSED")), HrCase.class);
    }

    /** Current (not replaced, not expired) document types on file. */
    public Set<String> currentDocTypes(String employeeId, LocalDate today) {
        Set<String> out = new HashSet<>();
        for (FileDoc d : mongo.find(new Query(Criteria.where("employeeId").is(employeeId).and("replacedById").is(null)), FileDoc.class)) {
            LocalDate exp = PeopleRules.parseDate(d.getExpiresOn());
            if (exp == null || !exp.isBefore(today)) out.add(d.getType());
        }
        return out;
    }

    /** Fills the computed list fields and hides pay from managers. */
    public Employee present(Employee e, boolean showPay) {
        LocalDate today = PeopleRules.today();
        List<String> required = PeopleRules.requiredFileDocs(e.getRole(), e.getEmploymentType());
        Set<String> have = currentDocTypes(e.getId(), today);
        e.setFileRequired(required.size());
        e.setFileHave((int) required.stream().filter(have::contains).count());
        e.setUntrainedControlled(PeopleRules.untrainedControlled(e.getRole(), training(e.getId()), today));
        Probation p = probation(e.getId());
        if (p != null && (p.getDecision() == null || "EXTEND".equals(p.getDecision()))) {
            e.setProbationEndOn(p.getExtendedTo() != null ? p.getExtendedTo() : p.getEndOn());
            LocalDate start = PeopleRules.parseDate(p.getStartOn());
            if (start != null) {
                for (String k : PeopleRules.CHECK_IN_KEYS) {
                    if (p.getCheckIns().stream().noneMatch(c -> k.equals(c.getKey()))) {
                        e.setNextCheckInOn(PeopleRules.checkInDue(start, k).toString());
                        break;
                    }
                }
            }
        }
        e.setOpenCases((int) mongo.count(new Query(Criteria.where("employeeId").is(e.getId()).and("status").ne("CLOSED")
                .and("routedTo").ne(showPay ? "__none__" : "HQ")), HrCase.class));
        if (!showPay) {
            e.setMonthlySalary(null);
            e.setAllowances(null);
        }
        return e;
    }

    // ================= Timeline =================

    public void timeline(Employee e, String text, String byName) {
        if (e == null) return;
        mongo.insert(TimelineEntry.builder().companyId(e.getCompanyId()).employeeId(e.getId()).at(System.currentTimeMillis())
                .text(text).byName(byName).build());
    }

    public List<TimelineEntry> timeline(String employeeId) {
        return mongo.find(new Query(Criteria.where("employeeId").is(employeeId)).with(Sort.by(Sort.Direction.DESC, "at")).limit(500), TimelineEntry.class);
    }

    // ================= Notifications =================

    public void smsTo(String phone, String text) {
        if (phone == null || phone.isBlank()) return;
        try {
            sms.send(NotificationRequestTemplate.builder().to(PhoneNumberUtils.normalizeGhana(phone)).body(text).build());
        } catch (RuntimeException ex) {
            log.warn("HR SMS failed: {}", ex.getMessage());
        }
    }

    /** The branch manager(s) of a station. */
    public void notifyManagers(String officeId, String text) {
        if (officeId == null) return;
        for (User m : userRepository.findByRoleAndOfficeIdsContaining(UserRole.MANAGER, officeId)) smsTo(m.getPhoneNumber(), text);
    }

    /** HQ HR: the company's admins. */
    public void notifyHq(String companyId, String text) {
        for (UserRole r : List.of(UserRole.ADMIN, UserRole.SUPERADMIN)) {
            for (User a : userRepository.findByRoleAndCompanyId(r, companyId)) smsTo(a.getPhoneNumber(), text);
        }
    }

    /** The employee: push for riders with the app, otherwise SMS. */
    public void notifyEmployee(Employee e, String title, String body, String route) {
        if (e == null) return;
        User u = e.getUserId() == null ? null : userRepository.findById(e.getUserId()).orElse(null);
        if (u != null && u.getRole() == UserRole.RIDER) {
            riderNotifier.notify(u, title, body, route, title + ": " + body);
        } else {
            smsTo(e.getPhoneNumber(), title + ": " + body);
        }
    }
}
