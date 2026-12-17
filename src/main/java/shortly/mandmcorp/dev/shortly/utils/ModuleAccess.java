package shortly.mandmcorp.dev.shortly.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import shortly.mandmcorp.dev.shortly.enums.AppModule;
import shortly.mandmcorp.dev.shortly.enums.UserRole;

/**
 * Module access rules (MODULE_ACCESS_BACKEND_SPEC), the backend copy of the frontend's modules.ts.
 * Pure, so it is unit-tested. Someone can open a module only when the company has it (products)
 * and the person was given it (modules); admins get every company product, the super admin everything.
 */
public final class ModuleAccess {

    private ModuleAccess() {}

    /** What a path needs before the role checks run. */
    public enum Need { NONE, MY_HR, PARCEL, HR, CONTACT_CENTRE, STORAGE }

    /** Modules a company is treated as having before its products list is set (today's behaviour). */
    public static final Set<AppModule> LEGACY_PRODUCTS = EnumSet.of(AppModule.PARCEL, AppModule.HR, AppModule.CONTACT_CENTRE);

    private static final Pattern MY_HR = Pattern.compile("^/api-[a-z-]+/people/me(/.*)?$");
    private static final Pattern HR = Pattern.compile("^/api-(admin|frontdesk|people)/people(/.*)?$|^/api-people(/.*)?$");

    /** Admin pages for users, settings and billing: open to every company admin whatever the company has. */
    private static final List<String> ADMIN_OPEN = List.of(
            "/api-admin/register", "/api-admin/users", "/api-admin/user/", "/api-admin/user-actions",
            "/api-admin/modules", "/api-admin/companies");

    public static Need need(String path) {
        if (path == null) return Need.NONE;
        if (path.startsWith("/api-storage/public/") || path.equals("/api-storage/public")) return Need.NONE;
        if (under(path, "/api-storage")) return Need.STORAGE;
        if (MY_HR.matcher(path).matches()) return Need.MY_HR;
        if (HR.matcher(path).matches()) return Need.HR;
        if (under(path, "/api-call-center")) return Need.CONTACT_CENTRE;
        if (under(path, "/api-frontdesk") || under(path, "/api-delivery") || under(path, "/api-rider")) return Need.PARCEL;
        if (under(path, "/api-admin")) {
            for (String open : ADMIN_OPEN) {
                if (open.endsWith("/") ? path.startsWith(open) : under(path, open)) return Need.NONE;
            }
            return Need.PARCEL;
        }
        return Need.NONE;
    }

    private static boolean under(String path, String base) {
        return path.equals(base) || path.startsWith(base + "/");
    }

    /** Parses stored module names, dropping unknown ones. Null stays null. */
    public static Set<AppModule> parse(Collection<String> names) {
        if (names == null) return null;
        Set<AppModule> out = EnumSet.noneOf(AppModule.class);
        for (String n : names) {
            AppModule m = parseOne(n);
            if (m != null) out.add(m);
        }
        return out;
    }

    public static AppModule parseOne(String name) {
        if (name == null) return null;
        try {
            return AppModule.valueOf(name.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The company's products, or the legacy set when they aren't set yet. */
    public static Set<AppModule> products(Collection<String> companyProducts) {
        Set<AppModule> p = parse(companyProducts);
        return p == null ? EnumSet.copyOf(LEGACY_PRODUCTS) : p;
    }

    /** A role's own module: what a person gets until the admin gives them more. */
    public static AppModule roleModule(UserRole role) {
        return role == UserRole.STORAGE ? AppModule.STORAGE : AppModule.PARCEL;
    }

    /**
     * The modules a person can open.
     *
     * @param companyProducts the company's products; null = legacy company (not migrated yet)
     * @param userModules the person's modules; null = not set yet
     */
    public static Set<AppModule> effective(UserRole role, Collection<String> userModules, Collection<String> companyProducts) {
        if (role == UserRole.SUPERADMIN) return EnumSet.allOf(AppModule.class);
        Set<AppModule> products = products(companyProducts);
        if (role == UserRole.ADMIN) return products;
        if (companyProducts == null) {
            // Legacy: today's behaviour. Role checks on the endpoints still decide HR and the contact centre.
            return products;
        }
        Set<AppModule> given = parse(userModules);
        if (given == null) given = EnumSet.of(roleModule(role));
        Set<AppModule> out = EnumSet.noneOf(AppModule.class);
        for (AppModule m : given) if (products.contains(m)) out.add(m);
        return out;
    }

    /** Whether a request with this need may go on. */
    public static boolean allowed(Need need, UserRole role, Collection<String> userModules, Collection<String> companyProducts) {
        if (need == Need.NONE) return true;
        if (role == UserRole.SUPERADMIN) return true;
        // My HR is open to every employee of a company that has HR; it doesn't need the HR module.
        if (need == Need.MY_HR) return products(companyProducts).contains(AppModule.HR);
        Set<AppModule> has = effective(role, userModules, companyProducts);
        return has.contains(AppModule.valueOf(need.name()));
    }

    /** The sentence shown with the 403. */
    public static String refusal(Need need) {
        return switch (need) {
            case PARCEL -> "You don't have access to parcels and deliveries. Ask your administrator.";
            case HR, MY_HR -> "You don't have access to HR. Ask your administrator.";
            case CONTACT_CENTRE -> "You don't have access to the contact centre. Ask your administrator.";
            case STORAGE -> "You don't have access to the Storage Hub. Ask your administrator.";
            case NONE -> "";
        };
    }

    /** Sorted names, the order the frontend lists modules in. */
    public static List<String> names(Set<AppModule> modules) {
        List<String> out = new ArrayList<>();
        for (AppModule m : AppModule.values()) if (modules.contains(m)) out.add(m.name());
        return out;
    }

    /**
     * Checks a modules list an admin wants to give someone: at least one, every one known and in the
     * company's products. Returns the error sentence, or null when it's fine.
     */
    public static String problem(Collection<String> requested, Collection<String> companyProducts) {
        if (requested == null || requested.isEmpty()) return "Give at least one module.";
        Set<AppModule> products = products(companyProducts);
        for (String r : requested) {
            AppModule m = parseOne(r);
            if (m == null || !products.contains(m)) return "Your company doesn't have that module.";
        }
        return null;
    }

    /** Clean, de-duplicated, ordered list of module names. */
    public static List<String> normalise(Collection<String> requested) {
        Set<AppModule> set = new LinkedHashSet<>();
        if (requested != null) for (String r : requested) {
            AppModule m = parseOne(r);
            if (m != null) set.add(m);
        }
        return names(set.isEmpty() ? EnumSet.noneOf(AppModule.class) : EnumSet.copyOf(set));
    }
}
