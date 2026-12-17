package shortly.mandmcorp.dev.shortly.controller.storage;

import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import shortly.mandmcorp.dev.shortly.dto.request.StorageRequests.*;
import shortly.mandmcorp.dev.shortly.model.storage.*;
import shortly.mandmcorp.dev.shortly.service.storagehub.*;

/**
 * Storage Hub staff endpoints (STORAGE_HUB_BACKEND_SPEC 3). The module guard requires the STORAGE module;
 * each service checks the caller's storage roles and facilities.
 */
@RestController
@RequestMapping("/api-storage")
@Tag(name = "Storage Hub", description = "Student luggage storage and custody")
@SecurityRequirement(name = "Bearer Authentication")
public class StorageController {

    private final StorageSetupService setup;
    private final StorageBookingService bookings;
    private final StorageReleaseService release;
    private final StorageItemService items;
    private final StoragePhotoService photos;
    private final StorageOpsService ops;
    private final StorageReportService reports;
    private final StorageLabels labels;

    public StorageController(StorageSetupService setup, StorageBookingService bookings, StorageReleaseService release,
                             StorageItemService items, StoragePhotoService photos, StorageOpsService ops, StorageReportService reports, StorageLabels labels) {
        this.setup = setup;
        this.bookings = bookings;
        this.release = release;
        this.items = items;
        this.photos = photos;
        this.ops = ops;
        this.reports = reports;
        this.labels = labels;
    }

    // ---- 3.1 Me, dashboard, lookup ----
    @GetMapping("/me")
    public StorageSetupService.StorageMe me() {
        StorageSetupService.StorageMe me = setup.me();
        reports.auditSignIn();
        return me;
    }

    @GetMapping("/dashboard")
    public StorageReportService.Dashboard dashboard(@RequestParam(required = false) String facilityId) { return reports.dashboard(facilityId); }

    @GetMapping("/lookup")
    public StorageReportService.LookupResult lookup(@RequestParam(required = false) String q, @RequestParam(required = false) String facilityId) {
        return reports.lookup(q, facilityId);
    }

    @GetMapping("/customers")
    public List<StorageCustomer> customers(@RequestParam(required = false) String q) { return reports.customers(q); }

    // ---- 3.2 Bookings ----
    @GetMapping("/bookings")
    public StorageBookingService.Page<StorageBooking> bookings(@RequestParam(required = false) String facilityId, @RequestParam(required = false) String status,
                                                              @RequestParam(required = false) String due, @RequestParam(required = false) String q,
                                                              @RequestParam(required = false) Integer page) {
        return bookings.list(facilityId, status, due, q, page);
    }

    @GetMapping("/bookings/{id}")
    public StorageBookingService.BookingDetail booking(@PathVariable String id) { return bookings.detail(id); }

    @PostMapping("/bookings")
    public StorageBookingService.BookingDetail createBooking(@RequestBody NewBooking body) { return bookings.create(body); }

    @PutMapping("/bookings/{id}")
    public StorageBookingService.BookingDetail updateBooking(@PathVariable String id, @RequestBody BookingUpdate body) { return bookings.update(id, body); }

    @PostMapping("/bookings/{id}/cancel")
    public StorageBookingService.BookingDetail cancel(@PathVariable String id, @RequestBody(required = false) ReasonBody body) {
        return bookings.cancel(id, body == null ? null : body.reason());
    }

    @PostMapping("/bookings/{id}/receipt/send")
    public Map<String, String> sendReceipt(@PathVariable String id) { return bookings.sendReceipt(id); }

    @PostMapping("/bookings/{id}/payments")
    public StoragePayment pay(@PathVariable String id, @RequestBody PaymentInput body) { return bookings.pay(id, body); }

    // ---- 3.3 Items ----
    @GetMapping("/items")
    public StorageBookingService.Page<StorageItem> items(@RequestParam(required = false) String facilityId, @RequestParam(required = false) String status,
                                                        @RequestParam(required = false) String locationId, @RequestParam(required = false) String q,
                                                        @RequestParam(defaultValue = "false") boolean incomplete,
                                                        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return items.list(facilityId, status, locationId, q, incomplete, page, size);
    }

    @GetMapping("/items/{id}")
    public StorageItemService.ItemDetail item(@PathVariable String id) { return items.detail(id); }

    @PostMapping("/items/{id}/receive")
    public StorageItem receive(@PathVariable String id, @RequestBody ReceiveBody body) { return items.receive(id, body); }

    @PostMapping("/items/{id}/move")
    public StorageItem move(@PathVariable String id, @RequestBody MoveBody body) { return items.move(id, body); }

    @PostMapping("/items/{id}/status")
    public StorageItem status(@PathVariable String id, @RequestBody StatusBody body) { return items.status(id, body); }

    @PostMapping("/items/{id}/photos")
    public StorageItem addPhoto(@PathVariable String id, @RequestBody PhotoBody body) { return items.addPhoto(id, body == null ? null : body.photoId()); }

    @PostMapping("/items/{id}/corrections")
    public StorageEvent correct(@PathVariable String id, @RequestBody CorrectionBody body) { return items.correct(id, body); }

    @PostMapping("/items/{id}/reverse-release")
    public StorageItem reverseRelease(@PathVariable String id, @RequestBody ReverseReleaseBody body) { return items.reverseRelease(id, body); }

    @PostMapping("/labels/printed")
    public Map<String, Integer> labelsPrinted(@RequestBody ItemIdsBody body) { return items.labelsPrinted(body == null ? null : body.itemIds()); }

    // ---- 3.4 Collection ----
    @PostMapping("/bookings/{id}/authorisations")
    public StorageAuthorisation authorise(@PathVariable String id, @RequestBody AuthorisationBody body) { return release.authorise(id, body); }

    @PostMapping("/authorisations/{id}/revoke")
    public StorageAuthorisation revoke(@PathVariable String id, @RequestBody(required = false) ReasonBody body) {
        return release.revoke(id, body == null ? null : body.reason());
    }

    @PostMapping("/bookings/{id}/release/otp")
    public StorageReleaseService.OtpSent sendCode(@PathVariable String id) { return release.sendCode(id); }

    @PostMapping("/bookings/{id}/release")
    public StorageReleaseService.ReleaseResult releaseItems(@PathVariable String id, @RequestBody ReleaseInput body) { return release.release(id, body); }

    // ---- 3.5 Photos ----
    @PostMapping(value = "/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public StoragePhotoService.PhotoView upload(@RequestPart("file") MultipartFile file, @RequestParam(required = false) String kind) {
        return photos.upload(file, kind);
    }

    @GetMapping("/photos/{id}/link")
    public StoragePhotoService.Link photoLink(@PathVariable String id) { return photos.link(id); }

    // ---- 3.6 Overrides ----
    @GetMapping("/overrides")
    public List<StorageOverride> overrides(@RequestParam(required = false) String status, @RequestParam(required = false) String facilityId) {
        return labels.overrides(ops.overrides(status, facilityId));
    }

    @PostMapping("/overrides")
    public StorageOverride requestOverride(@RequestBody OverrideBody body) { return labels.override(ops.requestOverride(body)); }

    @PostMapping("/overrides/{id}/decision")
    public StorageOverride decide(@PathVariable String id, @RequestBody DecisionBody body) { return labels.override(ops.decide(id, body)); }

    // ---- 3.7 Exceptions ----
    @GetMapping("/incidents")
    public List<StorageIncident> incidents(@RequestParam(required = false) String facilityId, @RequestParam(required = false) String status,
                                           @RequestParam(required = false) String category) {
        return labels.incidents(ops.incidents(facilityId, status, category));
    }

    @GetMapping("/incidents/{id}")
    public StorageIncident incident(@PathVariable String id) { return labels.incident(ops.incident(id)); }

    @PostMapping("/incidents")
    public StorageIncident openIncident(@RequestBody IncidentBody body) { return labels.incident(ops.open(body)); }

    @PostMapping("/incidents/{id}/actions")
    public StorageIncident incidentAction(@PathVariable String id, @RequestBody IncidentActionBody body) { return labels.incident(ops.action(id, body)); }

    @PostMapping("/incidents/{id}/resolve")
    public StorageIncident resolve(@PathVariable String id, @RequestBody ResolveBody body) { return labels.incident(ops.resolve(id, body)); }

    @PostMapping("/incidents/{id}/close")
    public StorageIncident close(@PathVariable String id) { return labels.incident(ops.close(id)); }

    // ---- 3.8 Stock counts ----
    @GetMapping("/counts")
    public List<StorageCount> counts(@RequestParam(required = false) String facilityId) { return labels.counts(ops.counts(facilityId)); }

    @PostMapping("/counts")
    public StorageCount startCount(@RequestBody CountBody body) { return labels.count(ops.startCount(body)); }

    @GetMapping("/counts/{id}")
    public StorageCount count(@PathVariable String id) { return labels.count(ops.count(id)); }

    @PostMapping("/counts/{id}/scan")
    public StorageOpsService.CountScan scan(@PathVariable String id, @RequestBody ScanBody body) {
        StorageOpsService.CountScan out = ops.scan(id, body);
        labels.count(out.count);
        return out;
    }

    @PostMapping("/counts/{id}/finish")
    public StorageCount finish(@PathVariable String id) { return labels.count(ops.finish(id)); }

    // ---- 3.9 Reports, exports, audit ----
    @GetMapping("/reports/{kind}")
    public StorageReportService.ReportResult report(@PathVariable String kind, @RequestParam(required = false) String facilityId,
                                                    @RequestParam(required = false) Long from, @RequestParam(required = false) Long to) {
        return reports.report(kind, facilityId, from, to);
    }

    @PostMapping("/exports")
    public Map<String, Boolean> export(@RequestBody ExportBody body) { return reports.export(body); }

    @GetMapping("/audit")
    public StorageBookingService.Page<StorageAudit> audit(@RequestParam(required = false) Long from, @RequestParam(required = false) Long to,
                                                         @RequestParam(required = false) String actor, @RequestParam(required = false) String action,
                                                         @RequestParam(required = false) Integer page) {
        return reports.audit(from, to, actor, action, page);
    }

    // ---- 3.10 Setup ----
    @GetMapping("/facilities")
    public List<StorageFacility> facilities() { return setup.facilities(); }

    @PostMapping("/facilities")
    public StorageFacility createFacility(@RequestBody StorageFacility body) { return setup.createFacility(body); }

    @PutMapping("/facilities/{id}")
    public StorageFacility updateFacility(@PathVariable String id, @RequestBody StorageFacility body) { return setup.updateFacility(id, body); }

    @GetMapping("/facilities/{id}/policy")
    public StoragePolicy policy(@PathVariable String id) { return setup.policy(id); }

    @PutMapping("/facilities/{id}/policy")
    public StoragePolicy savePolicy(@PathVariable String id, @RequestBody StoragePolicy body) { return setup.savePolicy(id, body); }

    @GetMapping("/facilities/{id}/locations")
    public List<StorageLocation> locations(@PathVariable String id) { return setup.locations(id); }

    @PostMapping("/locations")
    public StorageLocation createLocation(@RequestBody LocationBody body) { return setup.createLocation(body); }

    @PutMapping("/locations/{id}")
    public StorageLocation updateLocation(@PathVariable String id, @RequestBody LocationBody body) { return setup.updateLocation(id, body); }

    // ---- 3.11 Staff ----
    @GetMapping("/staff")
    public List<StorageStaff> staff() { return setup.staff(); }

    @PostMapping("/staff")
    public StorageStaff addStaff(@RequestBody StaffBody body) { return setup.addStaff(body); }

    @PutMapping("/staff/{id}")
    public StorageStaff updateStaff(@PathVariable String id, @RequestBody StaffBody body) { return setup.updateStaff(id, body); }
}
