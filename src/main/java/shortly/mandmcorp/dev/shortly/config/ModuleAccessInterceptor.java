package shortly.mandmcorp.dev.shortly.config;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.service.modules.CompanyProductsCache;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;
import shortly.mandmcorp.dev.shortly.utils.ModuleAccess;

/**
 * Server-side module guard (MODULE_ACCESS_BACKEND_SPEC): every module's endpoints refuse with 403 a
 * user who doesn't have that module. Runs after authentication, before the controller and its role
 * checks. The user is re-read from the database on every request, so a change of modules applies at once.
 */
@Component
public class ModuleAccessInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private final CompanyProductsCache products;

    public ModuleAccessInterceptor(CompanyProductsCache products) {
        this.products = products;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        ModuleAccess.Need need = ModuleAccess.need(path);
        if (need == ModuleAccess.Need.NONE) return true;
        User user = CurrentUser.getOrNull();
        if (user == null) return true; // Spring Security already answered 401/403 for anonymous calls.
        if (ModuleAccess.allowed(need, user.getRole(), user.getModules(), products.products(user.getCompanyId()))) return true;
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"message\":\"" + ModuleAccess.refusal(need).replace("\"", "\\\"") + "\",\"data\":null}");
        return false;
    }
}
