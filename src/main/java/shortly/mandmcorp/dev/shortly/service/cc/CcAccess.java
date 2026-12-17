package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.Objects;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

/**
 * Who may use the contact centre (spec 1): CALLCENTER agents, MANAGER (own station only) and ADMIN /
 * SUPERADMIN (every station, and the only ones who change the rules). Records of another company are 404.
 */
public final class CcAccess {

    private CcAccess() {}

    public static final String NOT_FOR_YOU = "The contact centre is for call-centre staff, branch managers and HQ.";
    private static final Set<UserRole> ALLOWED = Set.of(UserRole.CALLCENTER, UserRole.MANAGER, UserRole.ADMIN, UserRole.SUPERADMIN);

    public static User caller() {
        User u = CurrentUser.get();
        if (u.getRole() == null || !ALLOWED.contains(u.getRole())) throw forbidden(NOT_FOR_YOU);
        return u;
    }

    public static boolean isAgent(User u) { return u.getRole() == UserRole.CALLCENTER; }
    public static boolean isManager(User u) { return u.getRole() == UserRole.MANAGER; }
    public static boolean isAdmin(User u) { return u.getRole() == UserRole.ADMIN || u.getRole() == UserRole.SUPERADMIN; }
    public static boolean isSupervisor(User u) { return isManager(u) || isAdmin(u); }

    public static User supervisor() {
        User u = caller();
        if (!isSupervisor(u)) throw forbidden("Only a supervisor can do that.");
        return u;
    }

    public static User admin(String message) {
        User u = caller();
        if (!isAdmin(u)) throw forbidden(message);
        return u;
    }

    public static String officeOf(User u) {
        return CurrentUser.officeId(u);
    }

    /**
     * The station filter for lists. Managers are held to their own station (another one is 403); admins get
     * what they asked for (null = all); agents get what they asked for when they may work every station.
     */
    public static String stationFilter(User u, String requested, boolean agentsAllStations) {
        String req = requested == null || requested.isBlank() ? null : requested;
        if (isManager(u)) {
            String own = officeOf(u);
            if (own == null) throw forbidden("You have no station.");
            if (req != null && !req.equals(own)) throw forbidden("You can only see your own station.");
            return own;
        }
        if (isAgent(u) && !agentsAllStations) return officeOf(u);
        return req;
    }

    /** A manager touching another station's record: 403. */
    public static void requireStation(User u, String recordOfficeId) {
        if (isManager(u) && !Objects.equals(officeOf(u), recordOfficeId)) throw forbidden("That belongs to another station.");
    }

    /** Another company's record: 404, so its ids reveal nothing. */
    public static void requireCompany(User u, String recordCompanyId, String what) {
        if (!Objects.equals(u.getCompanyId(), recordCompanyId)) throw notFound(what + " not found");
    }

    public static ResponseStatusException forbidden(String m) { return new ResponseStatusException(HttpStatus.FORBIDDEN, m); }
    public static ResponseStatusException notFound(String m) { return new ResponseStatusException(HttpStatus.NOT_FOUND, m); }
    public static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT, m); }
    public static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
