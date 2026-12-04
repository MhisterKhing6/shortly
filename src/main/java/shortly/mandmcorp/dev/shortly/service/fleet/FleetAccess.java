package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.Objects;

import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

/**
 * Who is calling a fleet endpoint and what they may see (Part A): admins see every station of
 * their company, managers only their own station, riders only their own records.
 */
@Component
public class FleetAccess {

    public enum Kind { ADMIN, MANAGER, RIDER }

    public record Caller(User user, Kind kind, String companyId, String officeId) {
        public boolean isAdmin() { return kind == Kind.ADMIN; }
        public boolean isManager() { return kind == Kind.MANAGER; }
        public boolean isRider() { return kind == Kind.RIDER; }
        public String id() { return user.getUserId(); }
        public String name() { return user.getName(); }
    }

    public Caller caller() {
        User user = CurrentUser.get();
        UserRole role = user.getRole();
        String office = CurrentUser.officeId(user);
        if (role == UserRole.ADMIN || role == UserRole.SUPERADMIN) {
            return new Caller(user, Kind.ADMIN, user.getCompanyId(), office);
        }
        if (role == UserRole.MANAGER) {
            if (office == null) throw forbidden("Your account has no station, so fleet records can't be shown.");
            return new Caller(user, Kind.MANAGER, user.getCompanyId(), office);
        }
        if (role == UserRole.RIDER) {
            return new Caller(user, Kind.RIDER, user.getCompanyId(), office);
        }
        throw forbidden("You don't have access to fleet records.");
    }

    /** Caller who must be a manager or admin. */
    public Caller staff() {
        Caller c = caller();
        if (c.isRider()) throw forbidden("Only a manager or admin can do this.");
        return c;
    }

    public void requireAdmin(Caller c, String message) {
        if (!c.isAdmin()) throw forbidden(message);
    }

    /** Office to filter lists by: managers and riders get their own, admins the requested one (null = all). */
    public String officeFilter(Caller c, String requested) {
        if (c.isAdmin()) return requested == null || requested.isBlank() ? null : requested;
        return c.officeId();
    }

    /** True when the caller may see a record of this company and station. */
    public boolean canSee(Caller c, String companyId, String officeId) {
        if (!Objects.equals(c.companyId(), companyId)) return false;
        return c.isAdmin() || Objects.equals(c.officeId(), officeId);
    }

    /** 404 for records of another company or (for managers and riders) another station. */
    public void requireVisible(Caller c, String companyId, String officeId, String what) {
        if (!canSee(c, companyId, officeId)) throw notFound(what + " not found");
    }

    public static Criteria companyCriteria(Caller c) {
        return Criteria.where("companyId").is(c.companyId());
    }

    // ---- Error helpers ----
    public static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    public static ResponseStatusException forbidden(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, message);
    }

    public static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    public static FieldValidationException bad(String field, String message) {
        return new FieldValidationException(field, message);
    }

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
