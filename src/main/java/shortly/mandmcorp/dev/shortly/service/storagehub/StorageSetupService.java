package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.LocationBody;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.StaffBody;
import shortly.mandmcorp.dev.shortly.enums.AppModule;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.enums.UserStatusEnum;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.Company;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StaffSource;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StorageFacility;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem;
import shortly.mandmcorp.dev.shortly.model.storage.StorageLocation;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePolicy;
import shortly.mandmcorp.dev.shortly.model.storage.StorageStaff;
import shortly.mandmcorp.dev.shortly.service.modules.CompanyProductsCache;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import shortly.mandmcorp.dev.shortly.utils.ModuleAccess;
import shortly.mandmcorp.dev.shortly.utils.NotificationUtil;
import shortly.mandmcorp.dev.shortly.utils.OtpUtil;
import shortly.mandmcorp.dev.shortly.utils.PhoneNumberUtils;

/** Me, facilities, rules, locations and staff (sections 3.1, 3.10, 3.11). */
@Service
public class StorageSetupService {

    private final StorageCore core;
    private final StorageAccess access;
    private final PasswordEncoder passwordEncoder;
    private final CompanyProductsCache productsCache;
    private final StorageAdminGrant adminGrant;

    public StorageSetupService(StorageCore core, StorageAccess access, PasswordEncoder passwordEncoder, CompanyProductsCache productsCache,
                               StorageAdminGrant adminGrant) {
        this.core = core;
        this.adminGrant = adminGrant;
        this.access = access;
        this.passwordEncoder = passwordEncoder;
        this.productsCache = productsCache;
    }

    // ================= Me =================

    public record Org(String id, String name, List<String> products, String logoUrl) {}

    public record StorageMe(String userId, String name, Set<StorageRole> roles, List<StorageFacility> facilities,
                            boolean canSeeContacts, Org org) {}

    public StorageMe me() {
        Caller c = access.caller();
        Company company = core.mongo().findById(c.companyId(), Company.class);
        Criteria cr = Criteria.where("companyId").is(c.companyId()).and("active").is(true);
        if (!c.everyFacility()) cr = cr.and("_id").in(c.facilityIds());
        List<StorageFacility> facilities = core.mongo().find(new Query(cr).with(Sort.by("number")), StorageFacility.class);
        Org org = company == null ? new Org(c.companyId(), null, List.of(), null)
                : new Org(company.getId(), company.getDisplayName() != null ? company.getDisplayName() : company.getCompanyName(),
                        ModuleAccess.names(ModuleAccess.products(company.getProducts())), company.getCompanyLogo());
        return new StorageMe(c.id(), c.name(), c.roles(), facilities, c.canSeeContacts(), org);
    }

    // ================= Facilities =================

    public List<StorageFacility> facilities() {
        Caller c = access.require(Action.VIEW);
        Criteria cr = Criteria.where("companyId").is(c.companyId());
        if (!c.everyFacility()) cr = cr.and("_id").in(c.facilityIds());
        return core.mongo().find(new Query(cr).with(Sort.by("number")), StorageFacility.class);
    }

    public StorageFacility createFacility(StorageFacility body) {
        Caller c = access.require(Action.SETUP);
        checkFacility(c, body, null);
        long now = System.currentTimeMillis();
        StorageFacility f = StorageFacility.builder()
                .companyId(c.companyId())
                .name(body.getName().trim())
                .code(body.getCode().trim().toUpperCase(Locale.ROOT))
                .number((int) core.nextSeq("facility", c.companyId()))
                .address(body.getAddress()).phone(body.getPhone()).openingHours(body.getOpeningHours())
                .timezone(body.getTimezone() == null || body.getTimezone().isBlank() ? "Africa/Accra" : body.getTimezone())
                .operatingModel(body.getOperatingModel() == null ? "JOINT" : body.getOperatingModel())
                .officeId(body.getOfficeId())
                .active(true)
                .policy(StorageRules.defaultPolicy())
                .createdAt(now).updatedAt(now)
                .build();
        f = core.mongo().insert(f);
        core.audit(c, "FACILITY_CREATED", f.getCode(), "Facility " + f.getName() + " (" + f.getCode() + ") created", f.getId());
        return f;
    }

    public StorageFacility updateFacility(String id, StorageFacility body) {
        Caller c = access.require(Action.SETUP);
        StorageFacility f = core.facility(c, id);
        checkFacility(c, body, f);
        String before = describe(f);
        String code = body.getCode().trim().toUpperCase(Locale.ROOT);
        if (!code.equals(f.getCode()) && core.mongo().exists(new Query(Criteria.where("facilityId").is(f.getId())), StorageItem.class)) {
            throw StorageCore.conflict("The code starts every item ref, so it can't change once items exist.");
        }
        f.setName(body.getName().trim());
        f.setCode(code);
        f.setAddress(body.getAddress());
        f.setPhone(body.getPhone());
        f.setOpeningHours(body.getOpeningHours());
        if (body.getTimezone() != null && !body.getTimezone().isBlank()) f.setTimezone(body.getTimezone());
        if (body.getOperatingModel() != null) f.setOperatingModel(body.getOperatingModel());
        f.setOfficeId(body.getOfficeId());
        f.setActive(body.isActive());
        f.setUpdatedAt(System.currentTimeMillis());
        f = core.mongo().save(f);
        core.audit(c, "FACILITY_CHANGED", f.getCode(), before + " -> " + describe(f), f.getId());
        return f;
    }

    private void checkFacility(Caller c, StorageFacility body, StorageFacility existing) {
        Map<String, String> p = new LinkedHashMap<>();
        if (body == null || StorageRules.blank(body.getName())) p.put("name", "Enter the facility's name.");
        String codeProblem = StorageRules.facilityCodeProblem(body == null ? null : body.getCode());
        if (codeProblem != null) p.put("code", codeProblem);
        if (body != null && body.getTimezone() != null && !body.getTimezone().isBlank()) {
            try { java.time.ZoneId.of(body.getTimezone()); } catch (Exception e) { p.put("timezone", "Choose a valid timezone."); }
        }
        if (p.isEmpty()) {
            String code = body.getCode().trim().toUpperCase(Locale.ROOT);
            Criteria cr = Criteria.where("companyId").is(c.companyId()).and("code").is(code);
            if (existing != null) cr = cr.and("_id").ne(existing.getId());
            if (core.mongo().exists(new Query(cr), StorageFacility.class)) p.put("code", "Another facility already uses this code.");
        }
        if (!p.isEmpty()) throw new FieldValidationException(p);
    }

    private static String describe(StorageFacility f) {
        return "{name=" + f.getName() + ", code=" + f.getCode() + ", address=" + f.getAddress() + ", phone=" + f.getPhone()
                + ", hours=" + f.getOpeningHours() + ", timezone=" + f.getTimezone() + ", station=" + f.getOfficeId() + ", active=" + f.isActive() + "}";
    }

    // ================= Rules =================

    public StoragePolicy policy(String facilityId) {
        Caller c = access.require(Action.VIEW);
        return StorageCore.policy(core.facility(c, facilityId));
    }

    /** Changing the terms text or the prohibited list changes termsVersion (old bookings keep theirs). */
    public StoragePolicy savePolicy(String facilityId, StoragePolicy body) {
        Caller c = access.require(Action.SETUP);
        StorageFacility f = core.facility(c, facilityId);
        Map<String, String> p = StorageRules.policyProblems(body);
        if (!p.isEmpty()) throw new FieldValidationException(p);
        StoragePolicy before = StorageCore.policy(f);
        StoragePolicy after = body.toBuilder()
                .termsVersion(StorageRules.termsChanged(before, body) ? StorageRules.nextTermsVersion(before.getTermsVersion()) : before.getTermsVersion())
                .prohibitedItems(body.getProhibitedItems() == null ? new ArrayList<>() : body.getProhibitedItems())
                .build();
        core.mongo().updateFirst(new Query(Criteria.where("_id").is(f.getId())),
                new Update().set("policy", after).set("updatedAt", System.currentTimeMillis()), StorageFacility.class);
        core.audit(c, "RULES_CHANGED", f.getCode(), before + " -> " + after, f.getId());
        return after;
    }

    // ================= Locations =================

    public List<StorageLocation> locations(String facilityId) {
        Caller c = access.require(Action.VIEW);
        StorageFacility f = core.facility(c, facilityId);
        List<StorageLocation> all = core.mongo().find(new Query(Criteria.where("facilityId").is(f.getId())).with(Sort.by("code")), StorageLocation.class);
        Map<String, Integer> counts = heldCounts(f.getId());
        Map<String, StorageLocation> byId = new HashMap<>();
        all.forEach(l -> byId.put(l.getId(), l));
        for (StorageLocation l : all) {
            l.setItemCount(counts.getOrDefault(l.getId(), 0));
            l.setPath(StorageCore.path(byId, l.getId()));
        }
        return all;
    }

    /** Held items per location at a facility. */
    public Map<String, Integer> heldCounts(String facilityId) {
        Aggregation agg = Aggregation.newAggregation(
                Aggregation.match(Criteria.where("facilityId").is(facilityId).and("status").in(StorageRules.HELD).and("locationId").ne(null)),
                Aggregation.group("locationId").count().as("n"));
        Map<String, Integer> out = new HashMap<>();
        for (org.bson.Document d : core.mongo().aggregate(agg, StorageItem.class, org.bson.Document.class).getMappedResults()) {
            out.put(d.getString("_id"), ((Number) d.get("n")).intValue());
        }
        return out;
    }

    public StorageLocation createLocation(LocationBody body) {
        Caller c = access.require(Action.SETUP);
        if (body == null) throw new FieldValidationException("facilityId", "Choose a facility.");
        StorageFacility f = core.facility(c, body.facilityId());
        StorageLocation parent = parentOf(c, f, body.parentId());
        check(f, body, parent, null, null);
        long now = System.currentTimeMillis();
        StorageLocation l = core.mongo().insert(StorageLocation.builder()
                .companyId(c.companyId()).facilityId(f.getId()).parentId(parent == null ? null : parent.getId())
                .kind(body.kind()).name(body.name().trim()).code(body.code().trim().toUpperCase(Locale.ROOT))
                .capacity(body.capacity()).active(body.active() == null || body.active())
                .qrToken(StorageCore.token("sl_", 18)).createdAt(now).updatedAt(now)
                .build());
        core.audit(c, "LOCATION_CREATED", l.getCode(), l.getKind() + " " + l.getName() + " (capacity " + l.getCapacity() + ")", f.getId());
        l.setItemCount(0);
        return l;
    }

    public StorageLocation updateLocation(String id, LocationBody body) {
        Caller c = access.require(Action.SETUP);
        StorageLocation l = core.location(c, id);
        if (body == null) throw new FieldValidationException("name", "Enter a name.");
        if (body.facilityId() != null && !body.facilityId().equals(l.getFacilityId())) throw StorageCore.conflict("A location can't move to another facility.");
        if (!Objects.equals(emptyToNull(body.parentId()), l.getParentId())) throw StorageCore.conflict("A location can't move to another parent.");
        StorageFacility f = core.facility(c, l.getFacilityId());
        int held = core.heldAt(l.getId());
        boolean active = body.active() == null ? l.isActive() : body.active();
        if (!active && l.isActive() && (held > 0 || hasActiveChildren(l))) {
            throw StorageCore.conflict("This location still holds items (or open locations). Move them first.");
        }
        StorageLocation parent = parentOf(c, f, l.getParentId());
        LocationBody effective = new LocationBody(l.getFacilityId(), l.getParentId(), body.kind() == null ? l.getKind() : body.kind(),
                body.name(), body.code(), body.capacity(), active);
        check(f, effective, parent, l, held);
        String before = l.getKind() + " " + l.getName() + " " + l.getCode() + " cap=" + l.getCapacity() + " active=" + l.isActive();
        l.setKind(effective.kind());
        l.setName(body.name().trim());
        l.setCode(body.code().trim().toUpperCase(Locale.ROOT));
        l.setCapacity(body.capacity());
        l.setActive(active);
        l.setUpdatedAt(System.currentTimeMillis());
        l = core.mongo().save(l);
        core.audit(c, "LOCATION_CHANGED", l.getCode(), before + " -> " + l.getKind() + " " + l.getName() + " " + l.getCode()
                + " cap=" + l.getCapacity() + " active=" + l.isActive(), f.getId());
        l.setItemCount(held);
        return l;
    }

    private boolean hasActiveChildren(StorageLocation l) {
        return core.mongo().exists(new Query(Criteria.where("parentId").is(l.getId()).and("active").is(true)), StorageLocation.class);
    }

    private StorageLocation parentOf(Caller c, StorageFacility f, String parentId) {
        if (parentId == null || parentId.isBlank()) return null;
        StorageLocation p = core.location(c, parentId);
        if (!p.getFacilityId().equals(f.getId())) throw new FieldValidationException("parentId", "Choose a location in this facility.");
        return p;
    }

    private void check(StorageFacility f, LocationBody body, StorageLocation parent, StorageLocation existing, Integer heldNow) {
        Map<String, String> p = StorageRules.locationProblems(body.kind(), parent == null ? null : parent.getKind(),
                body.name(), body.code(), body.capacity(), heldNow);
        if (!p.containsKey("code")) {
            Criteria cr = Criteria.where("facilityId").is(f.getId()).and("code").is(body.code().trim().toUpperCase(Locale.ROOT));
            if (existing != null) cr = cr.and("_id").ne(existing.getId());
            if (core.mongo().exists(new Query(cr), StorageLocation.class)) p.put("code", "Another location in this facility uses this code.");
        }
        if (existing != null && existing.getKind() != body.kind() && StorageRules.isStorable(existing.getKind()) && heldNow != null && heldNow > 0
                && !StorageRules.isStorable(body.kind())) {
            p.put("kind", "It holds items, so it must stay a shelf or bay.");
        }
        if (!p.isEmpty()) throw new FieldValidationException(p);
    }

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    // ================= Staff =================

    /** Staff with storage roles. Company admins and managers get their default roles written down the first time. */
    public List<StorageStaff> staff() {
        Caller c = access.require(Action.STAFF);
        adminGrant.repair(c.companyId());
        for (UserRole r : List.of(UserRole.ADMIN, UserRole.MANAGER)) {
            for (User u : core.mongo().find(new Query(Criteria.where("companyId").is(c.companyId()).and("role").is(r.name())), User.class)) {
                if (access.staffOf(c.companyId(), u.getUserId()) != null) continue;
                List<StorageRole> roles = r == UserRole.ADMIN ? List.of(StorageRole.ADMIN)
                        : List.of(StorageRole.SUPERVISOR, StorageRole.INTAKE, StorageRole.STOREKEEPER, StorageRole.RELEASE);
                List<String> facilities = r == UserRole.ADMIN ? List.of() : linkedFacilities(c.companyId(), u.getOfficeIds());
                if (r == UserRole.MANAGER && facilities.isEmpty()) continue; // none until assigned
                insertStaff(c, u, roles, facilities, StaffSource.PARCELFLOW);
            }
        }
        return core.mongo().find(new Query(Criteria.where("companyId").is(c.companyId())).with(Sort.by("name")), StorageStaff.class);
    }

    private List<String> linkedFacilities(String companyId, List<String> officeIds) {
        if (officeIds == null || officeIds.isEmpty()) return List.of();
        return core.mongo().find(new Query(Criteria.where("companyId").is(companyId).and("officeId").in(officeIds)), StorageFacility.class)
                .stream().map(StorageFacility::getId).toList();
    }

    public StorageStaff addStaff(StaffBody body) {
        Caller c = access.require(Action.STAFF);
        checkStaff(c, body, true);
        String phone = PhoneNumberUtils.normalizeGhana(body.phone());
        User u = core.mongo().findOne(new Query(Criteria.where("phoneNumber").is(phone)), User.class);
        StorageStaff s;
        if (u != null) {
            if (!Objects.equals(u.getCompanyId(), c.companyId())) {
                throw new FieldValidationException("phone", "This number belongs to an account of another organisation.");
            }
            if (access.staffOf(c.companyId(), u.getUserId()) != null) {
                throw StorageCore.conflict(u.getName() + " is already on the staff list. Change their roles instead.");
            }
            s = insertStaff(c, u, body.roles(), facilityIds(body), StaffSource.PARCELFLOW);
            giveStorageModule(c.companyId(), u);
        } else {
            String password = OtpUtil.generateUserPassword();
            u = core.mongo().insert(User.builder()
                    .name(body.name().trim()).phoneNumber(phone).email(emptyToNull(body.email()))
                    .passwordHash(passwordEncoder.encode(password))
                    .status(UserStatusEnum.ACTIVE).role(UserRole.STORAGE).companyId(c.companyId())
                    .modules(List.of(AppModule.STORAGE.name()))
                    .createdAt(System.currentTimeMillis())
                    .build());
            s = insertStaff(c, u, body.roles(), facilityIds(body), StaffSource.STORAGE);
            core.sms(phone, NotificationUtil.loginCredentials(password, phone, u.getName(), "Storage Hub staff")
                    + " Please change your password after you sign in.");
        }
        if (body.active() != null && !body.active()) return updateStaff(s.getId(), body);
        core.audit(c, "STAFF_ADDED", s.getName(), "roles=" + s.getRoles() + " facilities=" + s.getFacilityIds() + " source=" + s.getSource(), null);
        return s;
    }

    public StorageStaff updateStaff(String id, StaffBody body) {
        Caller c = access.require(Action.STAFF);
        StorageStaff s = core.find(c, id, StorageStaff.class, "Staff member");
        checkStaff(c, body, false);
        boolean active = body.active() == null ? s.isActive() : body.active();
        List<StorageRole> roles = new ArrayList<>(EnumSet.copyOf(body.roles()));
        User person = core.mongo().findById(s.getUserId(), User.class);
        if (StorageAccess.isCompanyAdmin(person) && (!roles.contains(StorageRole.ADMIN) || !active)) {
            throw StorageCore.conflict(s.getName() + " is a company admin and always keeps the storage Admin role.");
        }
        if (Objects.equals(s.getUserId(), c.id()) && s.getRoles().contains(StorageRole.ADMIN) && (!roles.contains(StorageRole.ADMIN) || !active)) {
            throw StorageCore.conflict("You can't remove your own admin role.");
        }
        boolean wasActiveAdmin = s.isActive() && s.getRoles().contains(StorageRole.ADMIN);
        boolean staysActiveAdmin = active && roles.contains(StorageRole.ADMIN);
        if (wasActiveAdmin && !staysActiveAdmin && activeAdmins(c.companyId()) <= 1) {
            throw StorageCore.conflict("The organisation must keep at least one active storage admin.");
        }
        String before = "roles=" + s.getRoles() + " facilities=" + s.getFacilityIds() + " active=" + s.isActive();
        s.setName(StorageRules.blank(body.name()) ? s.getName() : body.name().trim());
        s.setEmail(emptyToNull(body.email()));
        s.setRoles(roles);
        s.setFacilityIds(facilityIds(body));
        s.setActive(active);
        s.setUpdatedAt(System.currentTimeMillis());
        s = core.mongo().save(s);
        if (s.getSource() == StaffSource.STORAGE) {
            // Storage-only accounts: deactivating blocks sign-in at once. They're never deleted (their names stay in history).
            core.mongo().updateFirst(new Query(Criteria.where("_id").is(s.getUserId())),
                    new Update().set("status", active ? UserStatusEnum.ACTIVE : UserStatusEnum.INACTIVE), User.class);
        }
        core.audit(c, "STAFF_CHANGED", s.getName(), before + " -> roles=" + s.getRoles() + " facilities=" + s.getFacilityIds() + " active=" + s.isActive(), null);
        return s;
    }

    /** Active storage admins: written-down ones plus company admins who have no staff record yet. */
    private long activeAdmins(String companyId) {
        long written = core.mongo().count(new Query(Criteria.where("companyId").is(companyId).and("active").is(true)
                .and("roles").is(StorageRole.ADMIN.name())), StorageStaff.class);
        long implicit = core.mongo().find(new Query(Criteria.where("companyId").is(companyId).and("role").is(UserRole.ADMIN.name())), User.class)
                .stream().filter(u -> access.staffOf(companyId, u.getUserId()) == null).count();
        return written + implicit;
    }

    private void checkStaff(Caller c, StaffBody body, boolean adding) {
        Map<String, String> p = new LinkedHashMap<>();
        if (body == null) throw new FieldValidationException("roles", "Give at least one role.");
        if (adding && StorageRules.blank(body.name())) p.put("name", "Enter their name.");
        if (adding && !StorageRules.validGhanaPhone(body.phone())) p.put("phone", "Enter a valid Ghana phone number.");
        if (body.roles() == null || body.roles().isEmpty()) p.put("roles", "Give at least one role.");
        for (String fid : body.facilityIds() == null ? List.<String>of() : body.facilityIds()) {
            if (!core.mongo().exists(new Query(Criteria.where("_id").is(fid).and("companyId").is(c.companyId())), StorageFacility.class)) {
                p.put("facilityIds", "Choose facilities of your organisation.");
            }
        }
        if (!p.isEmpty()) throw new FieldValidationException(p);
    }

    private static List<String> facilityIds(StaffBody body) {
        return body.facilityIds() == null ? new ArrayList<>() : new ArrayList<>(body.facilityIds());
    }

    private StorageStaff insertStaff(Caller c, User u, List<StorageRole> roles, List<String> facilities, StaffSource source) {
        long now = System.currentTimeMillis();
        if (StorageAccess.isCompanyAdmin(u) && !roles.contains(StorageRole.ADMIN)) {
            roles = new ArrayList<>(roles);
            roles.add(StorageRole.ADMIN);
        }
        return core.mongo().insert(StorageStaff.builder()
                .companyId(c.companyId()).userId(u.getUserId()).name(u.getName()).phone(u.getPhoneNumber()).email(u.getEmail())
                .roles(new ArrayList<>(EnumSet.copyOf(roles))).facilityIds(new ArrayList<>(facilities)).active(true).source(source)
                .createdAt(now).updatedAt(now)
                .build());
    }

    /** A ParcelFlow user given storage roles also needs the Storage module (admins already have it). */
    private void giveStorageModule(String companyId, User u) {
        if (u.getRole() == UserRole.ADMIN || u.getRole() == UserRole.SUPERADMIN) return;
        List<String> products = productsCache.products(companyId);
        Set<AppModule> has = ModuleAccess.effective(u.getRole(), u.getModules(), products);
        if (has.contains(AppModule.STORAGE)) return;
        has.add(AppModule.STORAGE);
        core.mongo().updateFirst(new Query(Criteria.where("_id").is(u.getUserId())), new Update().set("modules", ModuleAccess.names(has)), User.class);
    }
}
