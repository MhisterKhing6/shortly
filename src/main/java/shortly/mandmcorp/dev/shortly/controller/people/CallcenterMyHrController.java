package shortly.mandmcorp.dev.shortly.controller.people;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api-call-center/people/me")
@Tag(name = "My HR", description = "Own HR record (SOP Volume 9)")
@SecurityRequirement(name = "Bearer Authentication")
public class CallcenterMyHrController extends MePeopleEndpoints {
}
