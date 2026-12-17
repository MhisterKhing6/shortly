package shortly.mandmcorp.dev.shortly.controller.storage;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.tags.Tag;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageCore;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageReleaseService;

/** The student's receipt (STORAGE_HUB_BACKEND_SPEC 3.12): public, no token, rate-limited by IP. */
@RestController
@RequestMapping("/api-storage/public")
@Tag(name = "Storage Hub (public)", description = "Student receipt link")
public class StoragePublicController {

    private final StorageReleaseService release;

    public StoragePublicController(StorageReleaseService release) {
        this.release = release;
    }

    @GetMapping("/receipts/{token}")
    public StorageReleaseService.PublicReceipt receipt(@PathVariable String token) {
        return release.publicReceipt(token, StorageCore.clientIp());
    }
}
