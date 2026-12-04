package shortly.mandmcorp.dev.shortly.controller.fleet;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import shortly.mandmcorp.dev.shortly.service.fleet.DefectService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetReportService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetSettingsService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetUploadService;
import shortly.mandmcorp.dev.shortly.service.fleet.FuelService;
import shortly.mandmcorp.dev.shortly.service.fleet.IncidentService;
import shortly.mandmcorp.dev.shortly.service.fleet.InspectionService;
import shortly.mandmcorp.dev.shortly.service.fleet.VehicleService;

@RestController
@RequestMapping("/api-frontdesk/fleet")
@PreAuthorize("hasAnyRole('MANAGER', 'ADMIN', 'SUPERADMIN')")
@Tag(name = "Fleet (manager)", description = "Fleet & Riders (SOP Volume 7)")
@SecurityRequirement(name = "Bearer Authentication")
public class ManagerFleetController extends StaffFleetEndpoints {

    public ManagerFleetController(FleetSettingsService settings, FleetUploadService uploads, VehicleService vehicles,
                                  InspectionService inspections, DefectService defects, IncidentService incidents,
                                  FuelService fuel, FleetReportService reports) {
        super(settings, uploads, vehicles, inspections, defects, incidents, fuel, reports);
    }
}
