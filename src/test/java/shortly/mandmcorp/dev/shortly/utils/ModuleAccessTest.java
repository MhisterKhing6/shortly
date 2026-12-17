package shortly.mandmcorp.dev.shortly.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.enums.AppModule;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.utils.ModuleAccess.Need;

class ModuleAccessTest {

    @Test
    void pathsMapToTheirModule() {
        assertEquals(Need.NONE, ModuleAccess.need("/api-storage/public/receipts/rc_x"));
        assertEquals(Need.STORAGE, ModuleAccess.need("/api-storage/bookings"));
        assertEquals(Need.MY_HR, ModuleAccess.need("/api-rider/people/me"));
        assertEquals(Need.MY_HR, ModuleAccess.need("/api-admin/people/me/leave"));
        assertEquals(Need.HR, ModuleAccess.need("/api-admin/people/employees"));
        assertEquals(Need.HR, ModuleAccess.need("/api-frontdesk/people"));
        assertEquals(Need.CONTACT_CENTRE, ModuleAccess.need("/api-call-center/sms"));
        assertEquals(Need.PARCEL, ModuleAccess.need("/api-frontdesk/parcel"));
        assertEquals(Need.PARCEL, ModuleAccess.need("/api-rider/assignments"));
        assertEquals(Need.PARCEL, ModuleAccess.need("/api-admin/dashboard"));
        assertEquals(Need.NONE, ModuleAccess.need("/api-admin/users"));
        assertEquals(Need.NONE, ModuleAccess.need("/api-admin/user/123/modules"));
        assertEquals(Need.NONE, ModuleAccess.need("/api-admin/modules/migrate"));
        assertEquals(Need.NONE, ModuleAccess.need("/api-user/login"));
        assertEquals(Need.NONE, ModuleAccess.need("/api-storagex"));
    }

    @Test
    void legacyCompaniesKeepTodaysAccess() {
        assertTrue(ModuleAccess.allowed(Need.PARCEL, UserRole.FRONTDESK, null, null));
        assertTrue(ModuleAccess.allowed(Need.HR, UserRole.MANAGER, null, null));
        assertTrue(ModuleAccess.allowed(Need.CONTACT_CENTRE, UserRole.CALLCENTER, null, null));
        assertFalse(ModuleAccess.allowed(Need.STORAGE, UserRole.ADMIN, null, null));
    }

    @Test
    void adminGetsEveryProduct() {
        List<String> products = List.of("PARCEL", "STORAGE");
        assertEquals(Set.of(AppModule.PARCEL, AppModule.STORAGE), ModuleAccess.effective(UserRole.ADMIN, List.of("PARCEL"), products));
        assertTrue(ModuleAccess.allowed(Need.STORAGE, UserRole.SUPERADMIN, null, List.of("PARCEL")));
    }

    @Test
    void staffGetModulesInsideProducts() {
        List<String> products = List.of("PARCEL", "STORAGE");
        assertEquals(Set.of(AppModule.PARCEL), ModuleAccess.effective(UserRole.FRONTDESK, null, products));
        assertEquals(Set.of(AppModule.STORAGE), ModuleAccess.effective(UserRole.STORAGE, null, products));
        assertEquals(Set.of(AppModule.STORAGE), ModuleAccess.effective(UserRole.MANAGER, List.of("STORAGE", "HR"), products));
        assertFalse(ModuleAccess.allowed(Need.PARCEL, UserRole.STORAGE, null, products));
        assertTrue(ModuleAccess.allowed(Need.STORAGE, UserRole.MANAGER, List.of("PARCEL", "STORAGE"), products));
    }

    @Test
    void myHrNeedsOnlyTheCompanyProduct() {
        assertTrue(ModuleAccess.allowed(Need.MY_HR, UserRole.RIDER, List.of("PARCEL"), List.of("PARCEL", "HR")));
        assertFalse(ModuleAccess.allowed(Need.MY_HR, UserRole.RIDER, List.of("PARCEL"), List.of("PARCEL")));
    }

    @Test
    void validatesRequestedModules() {
        assertEquals("Give at least one module.", ModuleAccess.problem(List.of(), List.of("PARCEL")));
        assertEquals("Your company doesn't have that module.", ModuleAccess.problem(List.of("HR"), List.of("PARCEL")));
        assertEquals("Your company doesn't have that module.", ModuleAccess.problem(List.of("BOGUS"), List.of("PARCEL")));
        assertNull(ModuleAccess.problem(List.of("parcel"), List.of("PARCEL")));
        assertEquals(List.of("PARCEL", "STORAGE"), ModuleAccess.normalise(List.of("storage", "PARCEL", "parcel", "x")));
    }
}
