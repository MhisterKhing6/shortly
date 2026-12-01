package shortly.mandmcorp.dev.shortly.controller;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import shortly.mandmcorp.dev.shortly.annotation.TrackUserAction;
import shortly.mandmcorp.dev.shortly.dto.request.BulkSmsRequest;
import shortly.mandmcorp.dev.shortly.dto.request.CallCenterUpdateRequest;
import shortly.mandmcorp.dev.shortly.dto.response.BulkSmsResponse;
import shortly.mandmcorp.dev.shortly.dto.response.CallCenterStatsResponse;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.service.notification.sms.BulkSmsService;
import shortly.mandmcorp.dev.shortly.service.parcel.ParcelServiceInterface;

@RestController
@AllArgsConstructor
@RequestMapping("/api-call-center")
@Tag(name = "Call Center Management", description = "APIs for call center operations")
public class CallCenterController {

    private final ParcelServiceInterface parcelService;
    private final BulkSmsService bulkSmsService;

    @GetMapping("/parcels/uncalled")
    @Operation(summary = "Get parcels not called by call center",
               description = "Returns paginated parcels that have hasCallCenterSpokenToClient set to false or null, sorted by createdAt descending")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Parcels retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated"),
        @ApiResponse(responseCode = "403", description = "Insufficient privileges")
    })
    @TrackUserAction(action = "VIEW_UNCALLED_PARCELS", description = "Call center agent viewed parcels not yet called")
    public Page<Parcel> getUncalledParcels(
            @RequestParam(required = false) String officeId,
            Pageable pageable) {
        return parcelService.getUncalledCallCenterParcels(officeId, pageable);
    }

    @PutMapping("/parcels/{parcelId}/call-outcome")
    @Operation(summary = "Update call center outcome for a parcel",
               description = "Updates the callOutCome for a parcel. If callOutCome is REACHED, hasCallCenterSpokenToClient is automatically set to true.")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Parcel updated successfully"),
        @ApiResponse(responseCode = "404", description = "Parcel not found"),
        @ApiResponse(responseCode = "401", description = "User not authenticated"),
        @ApiResponse(responseCode = "403", description = "Insufficient privileges")
    })
    @TrackUserAction(action = "UPDATE_CALL_CENTER_OUTCOME", description = "Call center agent updated call outcome for a parcel")
    public Parcel updateCallCenterOutcome(@PathVariable String parcelId,
                                          @RequestBody @Valid CallCenterUpdateRequest request) {
        return parcelService.updateCallCenterOutcome(parcelId, request);
    }

    @GetMapping("/parcels/delivered-uncalled")
    @Operation(summary = "Get delivered parcels not yet called",
               description = "Returns paginated parcels that are delivered and hasCalled=false, filtered by the logged-in user's office.")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Parcels retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated"),
        @ApiResponse(responseCode = "403", description = "Insufficient privileges")
    })
    @TrackUserAction(action = "VIEW_DELIVERED_UNCALLED_PARCELS", description = "Call center agent viewed delivered parcels not yet called")
    public Page<Parcel> getDeliveredUncalledParcels(
            @RequestParam String officeId,
            Pageable pageable) {
        return parcelService.getDeliveredUncalledParcels(officeId, pageable);
    }

    @GetMapping("/parcels/not-delivered-uncalled")
    @Operation(summary = "Get undelivered parcels not yet called",
               description = "Returns paginated parcels that are not delivered and hasCalled=false, filtered by the logged-in user's office.")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Parcels retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated"),
        @ApiResponse(responseCode = "403", description = "Insufficient privileges")
    })
    @TrackUserAction(action = "VIEW_NOT_DELIVERED_UNCALLED_PARCELS", description = "Call center agent viewed undelivered parcels not yet called")
    public Page<Parcel> getNotDeliveredUncalledParcels(
            @RequestParam String officeId,
            Pageable pageable) {
        return parcelService.getNotDeliveredUncalledParcels(officeId, pageable);
    }

    @GetMapping("/stats")
    @Operation(summary = "Get call center statistics",
               description = "Returns statistics for parcels delivered yesterday: total delivered, reached, unreachable, and not yet called.")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Statistics retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "User not authenticated"),
        @ApiResponse(responseCode = "403", description = "Insufficient privileges")
    })
    @TrackUserAction(action = "VIEW_CALL_CENTER_STATS", description = "Call center agent viewed call center statistics")
    public CallCenterStatsResponse getCallCenterStats() {
        return parcelService.getCallCenterStats();
    }

    @PostMapping("/sms")
    @Operation(summary = "Send an SMS to a list of phone numbers",
               description = "Sends one plain (non-OTP) message through MNotify to every number given. Numbers are normalised to "
                       + "+<country code> form (0241234567 -> +233241234567); invalid ones are skipped and listed in invalidNumbers, "
                       + "duplicates are dropped. accepted=true means MNotify accepted the message.")
    @SecurityRequirement(name = "Bearer Authentication")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "MNotify answered; check accepted and providerMessage"),
        @ApiResponse(responseCode = "400", description = "Missing message, empty list, or no valid number"),
        @ApiResponse(responseCode = "403", description = "Only ADMIN, MANAGER and CALLCENTER may send"),
        @ApiResponse(responseCode = "502", description = "MNotify could not be reached")
    })
    @TrackUserAction(action = "SEND_BULK_SMS", description = "Sent an SMS to a list of phone numbers")
    public BulkSmsResponse sendSms(@RequestBody @Valid BulkSmsRequest request) {
        return bulkSmsService.send(request);
    }
}
