package shortly.mandmcorp.dev.shortly.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.service.modules.ModuleAdminService;

/** Module access (MODULE_ACCESS_BACKEND_SPEC 3): who has which module, and which modules a company has. */
@RestController
@RequestMapping("/api-admin")
@Tag(name = "Module access", description = "Modules per user and per company")
@SecurityRequirement(name = "Bearer Authentication")
public class ModuleAccessController {

    private final ModuleAdminService modules;

    public ModuleAccessController(ModuleAdminService modules) {
        this.modules = modules;
    }

    @PutMapping("/users/{userId}/modules")
    @Operation(summary = "Set a user's modules", description = "Company admin only. Every module must be one the company has.")
    public User setModules(@PathVariable String userId, @RequestBody ModuleAdminService.ModulesBody body) {
        return modules.setModules(userId, body);
    }

    @GetMapping("/companies/{companyId}/products")
    @Operation(summary = "A company's modules (super admin)")
    public ModuleAdminService.CompanyProducts products(@PathVariable String companyId) {
        return modules.products(companyId);
    }

    @PutMapping("/companies/{companyId}/products")
    @Operation(summary = "Switch a company's modules on or off (super admin)", description = "Switching one off hides it; data is kept.")
    public ModuleAdminService.CompanyProducts setProducts(@PathVariable String companyId, @RequestBody ModuleAdminService.ProductsBody body) {
        return modules.setProducts(companyId, body);
    }

    @PostMapping("/modules/migrate")
    @Operation(summary = "Give existing companies and users their modules (super admin, run once)")
    public Map<String, Object> migrate(@RequestParam(defaultValue = "false") boolean allModules) {
        return modules.migrate(allModules);
    }
}
