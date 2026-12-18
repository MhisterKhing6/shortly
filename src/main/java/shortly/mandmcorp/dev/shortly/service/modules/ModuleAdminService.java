package shortly.mandmcorp.dev.shortly.service.modules;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.AppModule;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.Company;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.UserAction;
import shortly.mandmcorp.dev.shortly.repository.CompanyRepository;
import shortly.mandmcorp.dev.shortly.repository.UserActionRepository;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAdminGrant;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;
import shortly.mandmcorp.dev.shortly.utils.ModuleAccess;

/**
 * Who has which module (MODULE_ACCESS_BACKEND_SPEC 3): the company admin gives people modules, the
 * super admin switches a company's products on and off. Every change is audited with the old and new lists.
 */
@Service
@Slf4j
public class ModuleAdminService {

    private final UserRepository userRepository;
    private final CompanyRepository companyRepository;
    private final UserActionRepository userActionRepository;
    private final MongoTemplate mongo;
    private final CompanyProductsCache productsCache;
    private final StorageAdminGrant storageAdmins;

    public ModuleAdminService(UserRepository userRepository, CompanyRepository companyRepository,
                              UserActionRepository userActionRepository, MongoTemplate mongo, CompanyProductsCache productsCache,
                              StorageAdminGrant storageAdmins) {
        this.storageAdmins = storageAdmins;
        this.userRepository = userRepository;
        this.companyRepository = companyRepository;
        this.userActionRepository = userActionRepository;
        this.mongo = mongo;
        this.productsCache = productsCache;
    }

    public record ModulesBody(List<String> modules) {}

    public record ProductsBody(List<String> products) {}

    public record CompanyProducts(String companyId, String companyName, List<String> products, boolean legacy) {}

    /** PUT /api-admin/users/{userId}/modules. Only ADMIN and SUPERADMIN, and only for users of their own company. */
    public User setModules(String userId, ModulesBody body) {
        User caller = CurrentUser.get();
        if (caller.getRole() != UserRole.ADMIN && caller.getRole() != UserRole.SUPERADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a company admin can change who has which module.");
        }
        User target = userRepository.findById(userId).orElse(null);
        if (target == null || (caller.getRole() != UserRole.SUPERADMIN && !Objects.equals(target.getCompanyId(), caller.getCompanyId()))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }
        if (target.getRole() == UserRole.ADMIN || target.getRole() == UserRole.SUPERADMIN) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Admins always have every module your company has.");
        }
        List<String> products = company(target.getCompanyId()).map(Company::getProducts).orElse(null);
        List<String> requested = body == null ? null : body.modules();
        String problem = ModuleAccess.problem(requested, products);
        if (problem != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, problem);

        List<String> before = target.getModules();
        List<String> after = ModuleAccess.normalise(requested);
        mongo.updateFirst(new Query(Criteria.where("_id").is(target.getUserId())), new Update().set("modules", after), User.class);
        target.setModules(after);
        audit(caller, "CHANGE_MODULES", "Changed modules of " + target.getName() + " (" + target.getUserId() + "): "
                + show(before) + " -> " + show(after));
        return target;
    }

    /** The company's products, for the super admin's tenant management. */
    public CompanyProducts products(String companyId) {
        requireSuperAdmin();
        Company c = company(companyId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found"));
        return view(c);
    }

    /**
     * Switches a company's modules on and off (super admin). Switching one off hides it for everyone in
     * the company; data is kept. Switching Storage on gives the company's managers the Storage module.
     */
    public CompanyProducts setProducts(String companyId, ProductsBody body) {
        User caller = requireSuperAdmin();
        Company c = company(companyId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found"));
        List<String> requested = body == null ? null : body.products();
        if (requested == null || requested.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A company needs at least one module.");
        }
        for (String r : requested) {
            if (ModuleAccess.parseOne(r) == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown module: " + r);
        }
        Set<AppModule> before = ModuleAccess.products(c.getProducts());
        List<String> after = ModuleAccess.normalise(requested);
        c.setProducts(after);
        c.setUpdatedAt(System.currentTimeMillis());
        companyRepository.save(c);
        productsCache.evict(companyId);

        if (!before.contains(AppModule.STORAGE) && after.contains(AppModule.STORAGE.name())) {
            for (User m : userRepository.findByRoleAndCompanyId(UserRole.MANAGER, companyId)) {
                Set<AppModule> has = ModuleAccess.effective(m.getRole(), m.getModules(), after);
                has.add(AppModule.STORAGE);
                mongo.updateFirst(new Query(Criteria.where("_id").is(m.getUserId())),
                        new Update().set("modules", ModuleAccess.names(has)), User.class);
            }
        }
        // Company admins are storage ADMIN at every facility; fix any old Staff entry that says otherwise.
        if (after.contains(AppModule.STORAGE.name())) storageAdmins.repair(companyId);
        audit(caller, "CHANGE_PRODUCTS", "Changed modules of company " + c.getCompanyName() + " (" + c.getId() + "): "
                + ModuleAccess.names(before) + " -> " + after);
        return view(c);
    }

    /**
     * One-off migration when module access ships (spec "Suggested migration"): companies without a products
     * list get PARCEL, plus HR and CONTACT_CENTRE when they already use them (or always, with allModules);
     * their people without a modules list get managers PARCEL+HR+CONTACT_CENTRE, callers PARCEL+CONTACT_CENTRE,
     * everyone else PARCEL (only modules the company has). Idempotent: migrated companies are skipped.
     */
    public Map<String, Object> migrate(boolean allModules) {
        User caller = requireSuperAdmin();
        int companies = 0;
        int users = 0;
        for (Company c : companyRepository.findAll()) {
            if (c.getProducts() != null) continue;
            Set<AppModule> products = EnumSet.of(AppModule.PARCEL);
            boolean usesHr = allModules || mongo.exists(new Query(Criteria.where("companyId").is(c.getId())), "people_employees");
            boolean usesCc = allModules || mongo.exists(new Query(Criteria.where("companyId").is(c.getId())
                    .and("role").is(UserRole.CALLCENTER.name())), User.class);
            if (usesHr) products.add(AppModule.HR);
            if (usesCc) products.add(AppModule.CONTACT_CENTRE);
            List<String> productNames = ModuleAccess.names(products);

            for (User u : mongo.find(new Query(Criteria.where("companyId").is(c.getId()).and("modules").is(null)), User.class)) {
                if (u.getRole() == null || u.getRole() == UserRole.ADMIN || u.getRole() == UserRole.SUPERADMIN) continue;
                Set<AppModule> given = switch (u.getRole()) {
                    case MANAGER -> EnumSet.of(AppModule.PARCEL, AppModule.HR, AppModule.CONTACT_CENTRE);
                    case CALLCENTER -> EnumSet.of(AppModule.PARCEL, AppModule.CONTACT_CENTRE);
                    case STORAGE -> EnumSet.of(AppModule.STORAGE);
                    default -> EnumSet.of(AppModule.PARCEL);
                };
                given.retainAll(products);
                if (given.isEmpty()) continue;
                mongo.updateFirst(new Query(Criteria.where("_id").is(u.getUserId())),
                        new Update().set("modules", ModuleAccess.names(given)), User.class);
                users++;
            }
            c.setProducts(productNames);
            companyRepository.save(c);
            productsCache.evict(c.getId());
            companies++;
            log.info("Module access migration: company {} gets {}", c.getId(), productNames);
        }
        // Every company with Storage (also ones migrated before): company admins get storage ADMIN back on their Staff entry.
        long storageAdminsFixed = 0;
        for (Company c : companyRepository.findAll()) {
            if (c.getProducts() != null && c.getProducts().contains(AppModule.STORAGE.name())) {
                storageAdminsFixed += storageAdmins.repair(c.getId());
            }
        }
        audit(caller, "MIGRATE_MODULES", "Module access migration: " + companies + " companies, " + users + " users, "
                + storageAdminsFixed + " storage admin entries fixed");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("companies", companies);
        out.put("users", users);
        out.put("storageAdminsFixed", storageAdminsFixed);
        return out;
    }

    private User requireSuperAdmin() {
        User caller = CurrentUser.get();
        if (caller.getRole() != UserRole.SUPERADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the platform owner can change a company's modules.");
        }
        return caller;
    }

    private java.util.Optional<Company> company(String id) {
        return id == null ? java.util.Optional.empty() : companyRepository.findById(id);
    }

    private static CompanyProducts view(Company c) {
        return new CompanyProducts(c.getId(), c.getCompanyName(),
                ModuleAccess.names(ModuleAccess.products(c.getProducts())), c.getProducts() == null);
    }

    private static String show(List<String> modules) {
        return modules == null ? "(role default)" : new ArrayList<>(modules).toString();
    }

    private void audit(User caller, String action, String description) {
        userActionRepository.save(UserAction.builder()
                .userId(caller.getUserId())
                .userName(caller.getName())
                .userEmai(caller.getEmail())
                .phoneNumber(caller.getPhoneNumber())
                .officeId(CurrentUser.officeId(caller))
                .companyId(caller.getCompanyId())
                .action(action)
                .description(description)
                .createdAt(System.currentTimeMillis())
                .build());
    }
}
