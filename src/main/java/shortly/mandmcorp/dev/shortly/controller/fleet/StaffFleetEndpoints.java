package shortly.mandmcorp.dev.shortly.controller.fleet;

import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import io.swagger.v3.oas.annotations.Operation;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetDocument;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetSettings;
import shortly.mandmcorp.dev.shortly.model.fleet.FuelEntry;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderObservation;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleCheckout;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleDisposal;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleTransfer;
import shortly.mandmcorp.dev.shortly.model.fleet.WorkOrder;
import shortly.mandmcorp.dev.shortly.service.fleet.DefectService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetReportService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetSettingsService;
import shortly.mandmcorp.dev.shortly.service.fleet.FleetUploadService;
import shortly.mandmcorp.dev.shortly.service.fleet.FuelService;
import shortly.mandmcorp.dev.shortly.service.fleet.IncidentService;
import shortly.mandmcorp.dev.shortly.service.fleet.InspectionService;
import shortly.mandmcorp.dev.shortly.service.fleet.VehicleService;

/**
 * Fleet & Riders endpoints for managers (/api-frontdesk/fleet) and admins (/api-admin/fleet). Both
 * paths have identical shapes; what a caller sees is decided by their role (managers: own station).
 */
public abstract class StaffFleetEndpoints {

    protected final FleetSettingsService settings;
    protected final FleetUploadService uploads;
    protected final VehicleService vehicles;
    protected final InspectionService inspections;
    protected final DefectService defects;
    protected final IncidentService incidents;
    protected final FuelService fuel;
    protected final FleetReportService reports;

    protected StaffFleetEndpoints(FleetSettingsService settings, FleetUploadService uploads, VehicleService vehicles,
                                  InspectionService inspections, DefectService defects, IncidentService incidents,
                                  FuelService fuel, FleetReportService reports) {
        this.settings = settings;
        this.uploads = uploads;
        this.vehicles = vehicles;
        this.inspections = inspections;
        this.defects = defects;
        this.incidents = incidents;
        this.fuel = fuel;
        this.reports = reports;
    }

    // ---- Part B ----
    @GetMapping("/settings")
    @Operation(summary = "Fleet rules (defaults until saved)")
    public FleetSettings getSettings() { return settings.get(); }

    @PutMapping("/settings")
    @Operation(summary = "Save fleet rules (admin only)")
    public FleetSettings saveSettings(@RequestBody FleetSettings body) { return settings.save(body); }

    @PostMapping(value = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a photo or PDF (max 8 MB); returns {url}")
    public Map<String, String> upload(@RequestParam("file") MultipartFile file) { return uploads.upload(file); }

    // ---- Part C: vehicles ----
    @GetMapping("/vehicles")
    public List<Vehicle> listVehicles(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                      @RequestParam(required = false) String officeId) {
        return vehicles.list(status, q, officeId);
    }

    @GetMapping("/vehicles/{id}")
    public VehicleService.VehicleDetail vehicle(@PathVariable String id) { return vehicles.detail(id); }

    @PostMapping("/vehicles")
    public Vehicle createVehicle(@RequestBody FleetRequests.VehicleBody body) { return vehicles.create(body); }

    @PutMapping("/vehicles/{id}")
    public Vehicle updateVehicle(@PathVariable String id, @RequestBody FleetRequests.VehicleBody body) { return vehicles.update(id, body); }

    @PostMapping("/vehicles/{id}/status")
    public Vehicle vehicleStatus(@PathVariable String id, @RequestBody FleetRequests.StatusBody body) { return vehicles.changeStatus(id, body); }

    @PostMapping("/vehicles/{id}/disposal")
    public VehicleDisposal requestDisposal(@PathVariable String id, @RequestBody FleetRequests.DisposalBody body) {
        return vehicles.requestDisposal(id, body);
    }

    @PostMapping("/vehicles/{id}/disposal/decision")
    @Operation(summary = "Approve or reject a disposal (admin only)")
    public VehicleDisposal decideDisposal(@PathVariable String id, @RequestBody FleetRequests.DecisionBody body) {
        return vehicles.decideDisposal(id, body);
    }

    // ---- Part C: documents ----
    @GetMapping("/documents")
    public List<FleetDocument> documents(@RequestParam(required = false) String ownerType, @RequestParam(required = false) String ownerId,
                                         @RequestParam(required = false) Integer expiringWithinDays, @RequestParam(required = false) String officeId) {
        return vehicles.documents(ownerType, ownerId, expiringWithinDays, officeId);
    }

    @PostMapping("/documents")
    public FleetDocument addDocument(@RequestBody FleetRequests.DocumentBody body) { return vehicles.addDocument(body); }

    // ---- Part C: transfers ----
    @GetMapping("/transfers")
    public List<VehicleTransfer> transfers(@RequestParam(required = false) String status, @RequestParam(required = false) String officeId) {
        return vehicles.transfers(status, officeId);
    }

    @PostMapping("/transfers")
    public VehicleTransfer sendTransfer(@RequestBody FleetRequests.TransferBody body) { return vehicles.send(body); }

    @PostMapping("/transfers/{id}/receive")
    public VehicleTransfer receiveTransfer(@PathVariable String id, @RequestBody FleetRequests.ReceiveBody body) {
        return vehicles.receive(id, body);
    }

    // ---- Part D ----
    @GetMapping("/inspections")
    public List<Inspection> listInspections(@RequestParam(required = false) String date, @RequestParam(required = false) String vehicleId,
                                            @RequestParam(required = false) String riderId, @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String officeId) {
        return inspections.list(date, vehicleId, riderId, status, officeId);
    }

    @PostMapping("/inspections/{id}/verify")
    public Inspection verifyInspection(@PathVariable String id, @RequestBody FleetRequests.DecisionBody body) {
        return inspections.verify(id, body);
    }

    @GetMapping("/readiness")
    public List<InspectionService.ReadinessRow> readiness(@RequestParam(required = false) String officeId) {
        return inspections.readiness(officeId);
    }

    @PostMapping("/checkouts")
    public VehicleCheckout checkout(@RequestBody FleetRequests.CheckoutBody body) { return inspections.checkout(body); }

    @GetMapping("/checkouts")
    public List<VehicleCheckout> checkouts(@RequestParam(required = false) String date, @RequestParam(required = false) String status,
                                           @RequestParam(required = false) String officeId, @RequestParam(required = false) String vehicleId) {
        return inspections.checkouts(date, status, officeId, vehicleId);
    }

    @PostMapping("/checkouts/{id}/return")
    public VehicleCheckout checkin(@PathVariable String id, @RequestBody FleetRequests.ReturnBody body) { return inspections.checkin(id, body); }

    // ---- Part E ----
    @GetMapping("/defects")
    public List<Defect> listDefects(@RequestParam(required = false) String status, @RequestParam(required = false) String vehicleId,
                                    @RequestParam(required = false) String officeId) {
        return defects.list(status, vehicleId, officeId);
    }

    @PostMapping("/defects")
    public Defect reportDefect(@RequestBody FleetRequests.DefectBody body) { return defects.report(body); }

    @PostMapping("/defects/{id}/disposition")
    public Defect defectDisposition(@PathVariable String id, @RequestBody FleetRequests.DefectDispositionBody body) {
        return defects.disposition(id, body);
    }

    @PostMapping("/defects/{id}/close")
    public Defect closeDefect(@PathVariable String id, @RequestBody(required = false) FleetRequests.NoteBody body) {
        return defects.close(id, body);
    }

    @GetMapping("/work-orders")
    public List<WorkOrder> listWorkOrders(@RequestParam(required = false) String status, @RequestParam(required = false) String vehicleId,
                                          @RequestParam(required = false) String officeId) {
        return defects.listWorkOrders(status, vehicleId, officeId);
    }

    @PostMapping("/work-orders")
    public WorkOrder createWorkOrder(@RequestBody FleetRequests.WorkOrderBody body) { return defects.createWorkOrder(body); }

    @PostMapping("/work-orders/{id}/quote")
    public WorkOrder quote(@PathVariable String id, @RequestBody FleetRequests.QuoteBody body) { return defects.quote(id, body); }

    @PostMapping("/work-orders/{id}/decision")
    @Operation(summary = "Approve or reject a quote (admin only above repairApprovalLimit)")
    public WorkOrder decide(@PathVariable String id, @RequestBody FleetRequests.DecisionBody body) { return defects.decide(id, body); }

    @PostMapping("/work-orders/{id}/send")
    public WorkOrder sendToWorkshop(@PathVariable String id, @RequestBody(required = false) FleetRequests.OdometerBody body) {
        return defects.send(id, body);
    }

    @PostMapping("/work-orders/{id}/complete")
    public WorkOrder complete(@PathVariable String id, @RequestBody FleetRequests.CompleteBody body) { return defects.complete(id, body); }

    @PostMapping("/work-orders/{id}/verify")
    public WorkOrder verifyWorkOrder(@PathVariable String id, @RequestBody FleetRequests.VerifyBody body) { return defects.verify(id, body); }

    @PostMapping("/work-orders/{id}/cancel")
    public WorkOrder cancel(@PathVariable String id, @RequestBody FleetRequests.ReasonBody body) { return defects.cancel(id, body); }

    // ---- Part F ----
    @GetMapping("/incidents")
    public List<Incident> listIncidents(@RequestParam(required = false) String status, @RequestParam(required = false) String type,
                                        @RequestParam(required = false) String officeId) {
        return incidents.list(status, type, officeId);
    }

    @GetMapping("/incidents/{id}")
    public Incident incident(@PathVariable String id) { return incidents.get(id); }

    @PostMapping("/incidents")
    public Incident reportIncident(@RequestBody FleetRequests.IncidentBody body) { return incidents.report(body); }

    @PostMapping("/incidents/{id}/handover")
    public Incident handover(@PathVariable String id, @RequestBody FleetRequests.HandoverBody body) { return incidents.handover(id, body); }

    @PutMapping("/incidents/{id}")
    public Incident updateIncident(@PathVariable String id, @RequestBody FleetRequests.IncidentUpdateBody body) { return incidents.update(id, body); }

    @PostMapping("/incidents/{id}/close")
    public Incident closeIncident(@PathVariable String id, @RequestBody FleetRequests.IncidentCloseBody body) { return incidents.close(id, body); }

    // ---- Part G ----
    @GetMapping("/fuel")
    public List<FuelEntry> listFuel(@RequestParam(required = false) String vehicleId, @RequestParam(required = false) Long from,
                                    @RequestParam(required = false) Long to, @RequestParam(required = false) String officeId) {
        return fuel.list(vehicleId, from, to, officeId);
    }

    @PostMapping("/fuel")
    public FuelEntry addFuel(@RequestBody FleetRequests.FuelBody body) { return fuel.add(body); }

    // ---- Part H ----
    @GetMapping("/dashboard")
    public FleetReportService.Dashboard dashboard(@RequestParam(required = false) Long from, @RequestParam(required = false) Long to,
                                                  @RequestParam(required = false) String officeId) {
        return reports.dashboard(from, to, officeId);
    }

    @GetMapping("/riders/performance")
    public List<FleetReportService.RiderPerformance> riderPerformance(@RequestParam(required = false) Long from,
                                                                      @RequestParam(required = false) Long to,
                                                                      @RequestParam(required = false) String officeId) {
        return reports.riderPerformance(from, to, officeId);
    }

    @GetMapping("/riders/observations")
    public List<RiderObservation> observations(@RequestParam(required = false) String riderId, @RequestParam(required = false) String officeId) {
        return reports.observations(riderId, officeId);
    }

    @PostMapping("/riders/{riderId}/observations")
    public RiderObservation observe(@PathVariable String riderId, @RequestBody FleetRequests.ObservationBody body) {
        return reports.observe(riderId, body);
    }
}
