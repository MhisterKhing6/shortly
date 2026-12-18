package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageStaff;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

/**
 * Who is calling the Storage Hub (section 2.3): their storage roles and facilities. A company ADMIN is always a
 * storage ADMIN at every facility. Everyone else's roles come from the storage_staff record; without one, a
 * MANAGER is supervisor, intake, storekeeper and release at the facilities linked to their station, until an
 * admin changes them.
 */
@Component
public class StorageAccess {

    public static final String NO_ROLE = "You don't have a Storage Hub role. Ask your administrator to add you.";
    public static final String OTHER_FACILITY = "You don't work at that facility.";

    private final MongoTemplate mongo;

    public StorageAccess(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    public record Caller(User user, String companyId, Set<StorageRole> roles, boolean everyFacility, Set<String> facilityIds) {
        public String id() { return user.getUserId(); }
        public String name() { return user.getName(); }
        public boolean can(Action a) { return StorageRules.can(roles, a); }
        public boolean supervisor() { return StorageRules.isSupervisor(roles); }
        public boolean canSeeContacts() { return can(Action.SEE_CONTACTS); }
        public boolean worksAt(String facilityId) { return everyFacility || facilityIds.contains(facilityId); }
    }

    /** The caller, with at least one storage role (403 otherwise). */
    public Caller caller() {
        User u = CurrentUser.get();
        if (u.getCompanyId() == null) throw forbidden(NO_ROLE);
        StorageStaff staff = staffOf(u.getCompanyId(), u.getUserId());
        Set<StorageRole> roles = EnumSet.noneOf(StorageRole.class);
        Set<String> facilities = new HashSet<>();
        boolean every;
        if (isCompanyAdmin(u)) {
            // Company admins always run the Storage Hub: storage ADMIN at every facility, whatever their
            // Staff entry says (an old or wrongly edited entry must never lock the company out of setup).
            roles.add(StorageRole.ADMIN);
            if (staff != null && staff.getRoles() != null) roles.addAll(staff.getRoles());
            every = true;
        } else if (staff != null) {
            if (!staff.isActive()) throw forbidden("Your Storage Hub access has been switched off. Ask your administrator.");
            if (staff.getRoles() != null) roles.addAll(staff.getRoles());
            if (staff.getFacilityIds() != null) facilities.addAll(staff.getFacilityIds());
            every = roles.contains(StorageRole.ADMIN) || facilities.isEmpty();
        } else if (u.getRole() == UserRole.MANAGER) {
            roles.addAll(EnumSet.of(StorageRole.SUPERVISOR, StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.RELEASE));
            facilities.addAll(facilitiesOfStations(u.getCompanyId(), u.getOfficeIds()));
            every = false; // none until a facility is linked to their station or they're assigned one
        } else {
            every = false;
        }
        if (roles.isEmpty()) throw forbidden(NO_ROLE);
        return new Caller(u, u.getCompanyId(), roles, every, facilities);
    }

    /** The caller, allowed to do the action (403 with a sentence otherwise). */
    public Caller require(Action a) {
        Caller c = caller();
        require(c, a);
        return c;
    }

    public static void require(Caller c, Action a) {
        if (!c.can(a)) throw forbidden(StorageRules.refusal(a));
    }

    public static void requireFacility(Caller c, String facilityId) {
        if (facilityId == null || !c.worksAt(facilityId)) throw forbidden(OTHER_FACILITY);
    }

    /**
     * Facility ids a list should be filtered to: the requested one (403 when not the caller's), or all of the
     * caller's; null means every facility of the company.
     */
    public static List<String> facilityFilter(Caller c, String requested) {
        if (requested != null && !requested.isBlank()) {
            requireFacility(c, requested);
            return List.of(requested);
        }
        return c.everyFacility() ? null : new ArrayList<>(c.facilityIds());
    }

    public static Criteria scope(Caller c, String requestedFacilityId) {
        Criteria cr = Criteria.where("companyId").is(c.companyId());
        List<String> f = facilityFilter(c, requestedFacilityId);
        if (f != null) cr = cr.and("facilityId").in(f);
        return cr;
    }

    /** A company admin (or the platform owner): always a storage ADMIN at every facility. */
    public static boolean isCompanyAdmin(User u) {
        return u != null && (u.getRole() == UserRole.ADMIN || u.getRole() == UserRole.SUPERADMIN);
    }

    public StorageStaff staffOf(String companyId, String userId) {
        return mongo.findOne(new Query(Criteria.where("companyId").is(companyId).and("userId").is(userId)), StorageStaff.class);
    }

    private List<String> facilitiesOfStations(String companyId, List<String> officeIds) {
        if (officeIds == null || officeIds.isEmpty()) return List.of();
        return mongo.find(new Query(Criteria.where("companyId").is(companyId).and("officeId").in(officeIds)), StorageFacility.class)
                .stream().map(StorageFacility::getId).toList();
    }

    public static ResponseStatusException forbidden(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, message);
    }
}
