package shortly.mandmcorp.dev.shortly.controller;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import shortly.mandmcorp.dev.shortly.annotation.TrackUserAction;
import shortly.mandmcorp.dev.shortly.dto.request.DeliveryStatusUpdateRequest;
import shortly.mandmcorp.dev.shortly.dto.request.FuelRequestDto;
import shortly.mandmcorp.dev.shortly.dto.request.RiderStatusUpdateRequest;
import shortly.mandmcorp.dev.shortly.dto.response.UserResponse;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.FuelRequest;
import shortly.mandmcorp.dev.shortly.model.Reconcilations;
import shortly.mandmcorp.dev.shortly.service.parcel.ParcelServiceInterface;
import shortly.mandmcorp.dev.shortly.service.rider.RiderServiceInterface;
import shortly.mandmcorp.dev.shortly.service.user.UserServiceInterface;

@AllArgsConstructor
@RestController
@RequestMapping("/api-rider")
public class RiderController {
    private final UserServiceInterface userService;
    private final RiderServiceInterface riderService;
    private final ParcelServiceInterface parcelService;
    private final shortly.mandmcorp.dev.shortly.service.people.AttendanceService attendanceService;

    @PutMapping("/rider-status")
    @Operation(summary = "Update rider status", description = "Update authenticated rider's status (BUSY, OFFLINE, READY, ON_TRIP)")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Rider status updated successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated or not a rider")
    })
    @TrackUserAction(action = "UPDATE_RIDER_STATUS", description = "Rider updated their status")
    public UserResponse updateRiderStatus(@RequestBody @Valid RiderStatusUpdateRequest statusRequest) {
        UserResponse response = userService.updateRiderStatus(statusRequest);
        // The first time a rider goes online each day clocks them in (SOP Vol. 9 Part F).
        if (statusRequest.getRiderStatus() != null && statusRequest.getRiderStatus() != shortly.mandmcorp.dev.shortly.enums.RiderStatus.OFFLINE) {
            attendanceService.riderOnline(shortly.mandmcorp.dev.shortly.utils.CurrentUser.get());
        }
        return response;
    }

    

    @GetMapping("/assignments")
    @Operation(summary = "Get rider assignments", description = "Get all assignments for authenticated rider")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Assignments retrieved successfully")
    })
    public List<DeliveryAssignments> getRiderAssignments(
            @RequestParam(defaultValue = "false") boolean onlyUndelivered) {
        return riderService.getRiderAssignments(onlyUndelivered);
    }

    @PutMapping("/assignments/{assignmentId}/status")
    @Operation(summary = "Update delivery status", description = "Update delivery assignment status")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Status updated successfully"),
        @ApiResponse(responseCode = "404", description = "Assignment not found")
    })
    @TrackUserAction(action = "UPDATE_DELIVERY_STATUS", description = "Rider updated delivery assignment status")
    public DeliveryAssignments updateDeliveryStatus(@PathVariable String assignmentId,
                                           @RequestBody @Valid DeliveryStatusUpdateRequest statusRequest) {
        return riderService.updateDeliveryStatus(assignmentId, statusRequest);
    }

    @PutMapping("/manager/assignments/{assignmentId}/status")
    @Operation(summary = "Update delivery status", description = "Update delivery assignment status by manger or admin")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Status updated successfully"),
        @ApiResponse(responseCode = "404", description = "Assignment not found")
    })
    public DeliveryAssignments adminUpdateAssignment(@PathVariable String assignmentId, 
                                           @RequestBody @Valid DeliveryStatusUpdateRequest statusRequest) {
        return riderService.managerUpdateDeliveryStatus(assignmentId, statusRequest);
    }

    @GetMapping("/search")
    @Operation(summary = "Search by receiver phone", description = "Search undelivered assignments by receiver phone number")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Search results retrieved successfully")
    })
    public List<DeliveryAssignments> searchByReceiverPhone(
            @RequestParam String receiverPhone) {
        return riderService.searchByReceiverPhone(receiverPhone);
    }

    @GetMapping("/reconciliations")
    @Operation(summary = "Get rider reconciliations", description = "Get paginated reconciliations for authenticated rider sorted by creation date")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Reconciliations retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated")
    })
    @TrackUserAction(action = "VIEW_RIDER_RECONCILIATIONS", description = "Rider viewed their reconciliations")
    public Page<Reconcilations> getRiderReconciliations(@PageableDefault(size = 20, sort = "createdAt") Pageable pageable) {
        return riderService.getRiderReconciliations(pageable);
    }

    @GetMapping("/fuel-requests")
    @Operation(summary = "Get rider fuel requests", description = "Returns paginated fuel requests for the logged-in rider sorted by createdAt descending")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Fuel requests retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated")
    })
    public Page<FuelRequest> getRiderFuelRequests(Pageable pageable) {
        return riderService.getRiderFuelRequests(pageable);
    }

    @PostMapping("/fuel-request")
    @Operation(summary = "Create fuel request", description = "Create a fuel request for the authenticated rider")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Fuel request created successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated")
    })
    @TrackUserAction(action = "CREATE_FUEL_REQUEST", description = "Rider created a fuel request")
    public FuelRequest createFuelRequest(@RequestBody @Valid FuelRequestDto request) {
        return riderService.createFuelRequest(request);
    }

    @PutMapping("/assignments/update")
    @Operation(summary = "Update delivery assignment", description = "Update delivery assignment and sync changes to Parcel database. Available for RIDER, MANAGER, and ADMIN roles.")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Assignment updated successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated"),
        @ApiResponse(responseCode = "403", description = "Not authorized to update this assignment"),
        @ApiResponse(responseCode = "404", description = "Assignment not found")
    })
    @TrackUserAction(action = "UPDATE_DELIVERY_ASSIGNMENT", description = "User updated delivery assignment")
    public UserResponse updateDeliveryAssignment(@RequestBody @Valid shortly.mandmcorp.dev.shortly.dto.request.DeliveryAssignmentUpdateRequest updateRequest) {
        return riderService.updateDeliveryAssignment(updateRequest);
    }
}
