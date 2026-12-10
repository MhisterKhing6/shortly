package shortly.mandmcorp.dev.shortly.service.people;

import java.util.Objects;

import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

/** Who is calling a people endpoint (Part A): HQ sees all stations, a manager their own, everyone else only /me. */
@Component
public class PeopleAccess {

    public enum Kind { ADMIN, MANAGER, SELF }

    public record Caller(User user, Kind kind, String companyId, String officeId) {
        public boolean isAdmin() { return kind == Kind.ADMIN; }
        public boolean isManager() { return kind == Kind.MANAGER; }
        public String id() { return user.getUserId(); }
        public String name() { return user.getName(); }
    }

    /** Manager or admin (the HR Dashboard). */
    public Caller staff() {
        User u = CurrentUser.get();
        if (u.getRole() == UserRole.ADMIN || u.getRole() == UserRole.SUPERADMIN) return new Caller(u, Kind.ADMIN, u.getCompanyId(), CurrentUser.officeId(u));
        if (u.getRole() == UserRole.MANAGER) {
            String office = CurrentUser.officeId(u);
            if (office == null) throw forbidden("Your account has no station, so staff records can't be shown.");
            return new Caller(u, Kind.MANAGER, u.getCompanyId(), office);
        }
        throw forbidden("Only a branch manager or HQ can do this.");
    }

    /** Any logged-in staff member (My HR). */
    public Caller self() {
        User u = CurrentUser.get();
        if (u.getRole() == UserRole.VENDOR || u.getRole() == UserRole.CUSTOMER) throw forbidden("My HR is for staff.");
        return new Caller(u, Kind.SELF, u.getCompanyId(), CurrentUser.officeId(u));
    }

    public void requireAdmin(Caller c, String message) {
        if (!c.isAdmin()) throw forbidden(message);
    }

    /** Office filter: managers get their own station whatever was sent; admins the requested one (null = all). */
    public String officeFilter(Caller c, String requested) {
        if (c.isAdmin()) return requested == null || requested.isBlank() ? null : requested;
        return c.officeId();
    }

    public static Criteria company(Caller c) {
        return Criteria.where("companyId").is(c.companyId());
    }

    /** 404 when the employee doesn't exist or is of another company; 403 when a manager asks about another station. */
    public void requireVisible(Caller c, Employee e) {
        if (e == null || !Objects.equals(e.getCompanyId(), c.companyId())) throw notFound("Staff member not found");
        if (c.isManager() && !Objects.equals(e.getOfficeId(), c.officeId())) throw forbidden(e.getName() + " works at another station.");
    }

    /**
     * Record scope check: 404 when missing or of another company; 403 when a manager asks about a record of
     * another station (a 404 would read as "HR isn't available on the server" in the app).
     */
    public static void requireStation(Caller c, boolean exists, String companyId, String what, String... officeIds) {
        if (!exists || !Objects.equals(companyId, c.companyId())) throw notFound(what + " not found");
        if (!c.isManager()) return;
        for (String o : officeIds) if (Objects.equals(o, c.officeId())) return;
        throw forbidden("This " + what.toLowerCase() + " belongs to another station.");
    }

    /** Round 2: an archived file is read-only. */
    public static void requireWritable(Employee e) {
        if ("ARCHIVED".equals(e.getStatus())) throw conflict(e.getName() + "'s file is archived and can't be changed.");
    }

    public static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT, m); }
    public static ResponseStatusException forbidden(String m) { return new ResponseStatusException(HttpStatus.FORBIDDEN, m); }
    public static ResponseStatusException notFound(String m) { return new ResponseStatusException(HttpStatus.NOT_FOUND, m); }
    public static ResponseStatusException badRequest(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
    public static FieldValidationException bad(String field, String m) { return new FieldValidationException(field, m); }

    /** 400 listing problems in one message. */
    public static void check(java.util.List<String> problems) {
        if (problems != null && !problems.isEmpty()) throw badRequest(String.join(". ", problems) + ".");
    }

    public static void checkFields(java.util.Map<String, String> problems) {
        if (problems != null && !problems.isEmpty()) throw new FieldValidationException(problems);
    }
}
