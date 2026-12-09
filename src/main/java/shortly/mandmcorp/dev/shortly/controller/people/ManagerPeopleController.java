package shortly.mandmcorp.dev.shortly.controller.people;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api-frontdesk/people")
@PreAuthorize("hasAnyRole('MANAGER', 'ADMIN', 'SUPERADMIN')")
@Tag(name = "People & HR (Manager)", description = "HR Dashboard (SOP Volume 9)")
@SecurityRequirement(name = "Bearer Authentication")
public class ManagerPeopleController extends StaffPeopleEndpoints {
}
