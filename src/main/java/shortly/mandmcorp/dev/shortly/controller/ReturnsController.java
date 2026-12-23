package shortly.mandmcorp.dev.shortly.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import shortly.mandmcorp.dev.shortly.annotation.TrackUserAction;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.returns.ParcelReturn;
import shortly.mandmcorp.dev.shortly.service.returns.ReturnRules;
import shortly.mandmcorp.dev.shortly.service.returns.ReturnService;

/** Return parcels to their sender (RETURNS_BACKEND_SPEC 4). FRONTDESK and MANAGER; the station comes from the token. */
@RestController
@RequestMapping("/api-frontdesk/returns")
@Tag(name = "Returns", description = "Parcels going back to their sender")
@SecurityRequirement(name = "Bearer Authentication")
public class ReturnsController {

    private final ReturnService returns;

    public ReturnsController(ReturnService returns) {
        this.returns = returns;
    }

    @GetMapping("/candidates")
    @Operation(summary = "Parcels to decide on", description = "At the caller's station: brought back by a rider or refused by the recipient, oldest first.")
    public List<ReturnService.Candidate> candidates() {
        return returns.candidates();
    }

    @PostMapping("/candidates/{parcelId}/deliver-again")
    @Operation(summary = "The recipient still wants it", description = "Clears the parcel's returned flag and any refusal. The failed assignment stays in the rider's record.")
    @TrackUserAction(action = "RETURN_DELIVER_AGAIN", description = "Chose to deliver a returned parcel again")
    public Parcel deliverAgain(@PathVariable String parcelId) {
        return returns.deliverAgain(parcelId);
    }

    @GetMapping
    @Operation(summary = "Returns of this station", description = "Starting at or going to the caller's station, newest first: every open one and those closed in the last 90 days.")
    public List<ParcelReturn> list() {
        return returns.list();
    }

    @GetMapping("/settings")
    @Operation(summary = "This station's return fee")
    public ReturnService.SettingsView settings() {
        return returns.settings();
    }

    @PutMapping("/settings")
    @Operation(summary = "Set this station's return fee", description = "Managers only. 0 or more, at most two decimals. New returns copy it.")
    @TrackUserAction(action = "RETURN_FEE_SET", description = "Changed the station's return fee")
    public ReturnService.SettingsView saveSettings(@RequestBody ReturnService.SettingsBody body) {
        return returns.saveSettings(body);
    }

    @GetMapping("/{id}")
    @Operation(summary = "One return")
    public ParcelReturn get(@PathVariable String id) {
        return returns.get(id);
    }

    @PostMapping
    @Operation(summary = "Start a return", description = "COLLECT_HERE starts READY_FOR_SENDER (the sender gets a text); STATION and DRIVER start WAITING_TO_LEAVE.")
    @TrackUserAction(action = "RETURN_START", description = "Started a return to the sender")
    public ParcelReturn start(@RequestBody ReturnRules.StartInput body) {
        return returns.start(body);
    }

    @PostMapping("/{id}/send")
    @Operation(summary = "The parcel leaves", description = "Starting station. driverName, driverPhoneNumber and vehicleNumber are required.")
    @TrackUserAction(action = "RETURN_SEND", description = "Sent a return on its way")
    public ParcelReturn send(@PathVariable String id, @RequestBody(required = false) ReturnService.SendBody body) {
        return returns.send(id, body);
    }

    @PostMapping("/{id}/arrive")
    @Operation(summary = "The parcel arrived", description = "Receiving station, route STATION. The sender gets a text.")
    @TrackUserAction(action = "RETURN_ARRIVE", description = "Confirmed a return arrived")
    public ParcelReturn arrive(@PathVariable String id) {
        return returns.arrive(id);
    }

    @PostMapping("/{id}/hand-over")
    @Operation(summary = "Handed to the sender", description = "collectedByName and collectedByPhone; with a fee, the payment as at the counter. The fee goes into this station's cash-up.")
    @TrackUserAction(action = "RETURN_HAND_OVER", description = "Handed a returned parcel to the sender")
    public ParcelReturn handOver(@PathVariable String id, @RequestBody(required = false) ReturnService.HandOverBody body) {
        return returns.handOver(id, body);
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a return", description = "Starting station, before the parcel leaves. The parcel is back where it was.")
    @TrackUserAction(action = "RETURN_CANCEL", description = "Cancelled a return to the sender")
    public ParcelReturn cancel(@PathVariable String id, @RequestBody(required = false) ReturnService.CancelBody body) {
        return returns.cancel(id, body);
    }
}
