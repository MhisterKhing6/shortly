package shortly.mandmcorp.dev.shortly.service.storagehub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StorageStaff;

/** Company admins are always storage ADMIN at every facility, whatever their Staff entry says (section 2.3). */
class StorageAccessAdminTest {

    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final StorageAccess access = new StorageAccess(mongo);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void signIn(UserRole role, StorageStaff staff) {
        User u = User.builder().userId("u1").name("Ama").role(role).companyId("c1").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(u, null, List.of()));
        when(mongo.findOne(any(Query.class), eq(StorageStaff.class))).thenReturn(staff);
    }

    private static StorageStaff staff(boolean active, StorageRole... roles) {
        return StorageStaff.builder().companyId("c1").userId("u1").roles(new ArrayList<>(List.of(roles)))
                .facilityIds(new ArrayList<>(List.of("f1"))).active(active).build();
    }

    @Test
    void adminWithoutStaffEntryIsStorageAdmin() {
        signIn(UserRole.ADMIN, null);
        StorageAccess.Caller c = access.caller();
        assertTrue(c.roles().contains(StorageRole.ADMIN));
        assertTrue(c.everyFacility());
    }

    @Test
    void adminWithManagerRolesOnStaffEntryStillGetsAdmin() {
        signIn(UserRole.ADMIN, staff(true, StorageRole.SUPERVISOR, StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.RELEASE));
        StorageAccess.Caller c = access.caller();
        assertTrue(c.roles().contains(StorageRole.ADMIN));
        assertTrue(c.everyFacility());
    }

    @Test
    void adminWithSwitchedOffEntryIsNotLockedOut() {
        signIn(UserRole.ADMIN, staff(false, StorageRole.INTAKE));
        assertTrue(access.caller().roles().contains(StorageRole.ADMIN));
    }

    @Test
    void switchedOffManagerIsStillRefused() {
        signIn(UserRole.MANAGER, staff(false, StorageRole.SUPERVISOR));
        ResponseStatusException e = assertThrows(ResponseStatusException.class, access::caller);
        assertEquals(403, e.getStatusCode().value());
    }

    @Test
    void managerKeepsTheirStaffEntryRoles() {
        signIn(UserRole.MANAGER, staff(true, StorageRole.SUPERVISOR));
        StorageAccess.Caller c = access.caller();
        assertEquals(java.util.Set.of(StorageRole.SUPERVISOR), c.roles());
        assertTrue(c.worksAt("f1"));
    }
}
