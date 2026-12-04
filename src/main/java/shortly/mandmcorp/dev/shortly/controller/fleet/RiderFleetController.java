package shortly.mandmcorp.dev.shortly.controller.fleet;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderDevice;
import shortly.mandmcorp.dev.shortly.service.fleet.DefectService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetSettingsService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetUploadService;
import shortly.mandmcorp.dev.shortly.service.fleet.IncidentService;
import shortly.mandmcorp.dev.shortly.service.fleet.InspectionService;
import shortly.mandmcorp.dev.shortly.service.fleet.RiderFleetService;
import shortly.mandmcorp.dev.shortly.service.tracking.PhoneLocationService;

/** Rider app: My bike (/api-rider/fleet), phone locations and push devices (/api-rider). */
@RestController
@RequestMapping("/api-rider")
@PreAuthorize("hasRole('RIDER')")
@RequiredArgsConstructor
@Tag(name = "Fleet (rider)", description = "My bike, phone GPS and push devices for the rider app")
@SecurityRequirement(name = "Bearer Authentication")
public class RiderFleetController {

    private final RiderFleetService riderFleet;
    private final InspectionService inspections;
    private final DefectService defects;
    private final IncidentService incidents;
    private final FleetUploadService uploads;
    private final FleetSettingsService settings;
    private final PhoneLocationService phoneLocations;

    @GetMapping("/fleet/today")
    @Operation(summary = "My bike today: vehicle, available vehicles, inspection, check-out, licence, open defects")
    public RiderFleetService.Today today() { return riderFleet.today(); }

    @PostMapping("/fleet/inspections")
    @Operation(summary = "Submit the daily inspection (disposition is computed on the server)")
    public Inspection inspect(@RequestBody FleetRequests.InspectionBody body) { return inspections.submit(body); }

    @GetMapping("/fleet/inspections")
    public List<Inspection> myInspections(@RequestParam(required = false) String date) {
        return inspections.list(date, null, null, null, null);
    }

    @PostMapping("/fleet/defects")
    public Defect reportDefect(@RequestBody FleetRequests.DefectBody body) { return defects.report(body); }

    @GetMapping("/fleet/defects")
    public List<Defect> myDefects(@RequestParam(required = false) String status, @RequestParam(required = false) String vehicleId) {
        return defects.list(status, vehicleId, null);
    }

    @PostMapping("/fleet/incidents")
    public Incident reportIncident(@RequestBody FleetRequests.IncidentBody body) { return incidents.report(body); }

    @GetMapping("/fleet/incidents")
    public List<Incident> myIncidents(@RequestParam(required = false) String status, @RequestParam(required = false) String type) {
        return incidents.list(status, type, null);
    }

    @GetMapping("/fleet/incidents/{id}")
    public Incident myIncident(@PathVariable String id) { return incidents.get(id); }

    @PostMapping(value = "/fleet/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, String> upload(@RequestParam("file") MultipartFile file) { return uploads.upload(file); }

    @GetMapping("/fleet/settings")
    public FleetSettings settings() { return settings.get(); }

    // ---- Part L2: phone GPS ----
    @PostMapping("/locations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Phone GPS points (up to 200, oldest first); duplicates are ignored")
    public void locations(@RequestBody FleetRequests.LocationBatch batch) { phoneLocations.store(batch); }

    // ---- Part L3: push devices ----
    @PostMapping("/devices")
    @Operation(summary = "Register this phone's FCM token for push notifications")
    public RiderDevice registerDevice(@RequestBody FleetRequests.DeviceBody body) { return phoneLocations.registerDevice(body); }

    @DeleteMapping("/devices/{token}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Forget this phone (on logout)")
    public void removeDevice(@PathVariable String token) { phoneLocations.removeDevice(token); }
}
