package shortly.mandmcorp.dev.shortly.service.fleet;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationInterface;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationRequestTemplate;
import shortly.mandmcorp.dev.shortly.service.notification.push.RiderNotifier;

/** Fleet SMS to managers/admins and push-or-SMS to riders. Never throws. */
@Service
public class FleetNotifier {

    private final FleetCore core;
    private final NotificationInterface sms;
    private final RiderNotifier riderNotifier;

    public FleetNotifier(FleetCore core, @Qualifier("smsNotification") NotificationInterface sms, RiderNotifier riderNotifier) {
        this.core = core;
        this.sms = sms;
        this.riderNotifier = riderNotifier;
    }

    public void smsManagers(String officeId, String text) {
        for (User m : core.managersOf(officeId)) smsTo(m.getPhoneNumber(), text);
    }

    public void smsAdmins(String companyId, String text) {
        for (User a : core.admins(companyId)) smsTo(a.getPhoneNumber(), text);
    }

    public void smsTo(String phone, String text) {
        if (phone == null || phone.isBlank()) return;
        try {
            sms.send(NotificationRequestTemplate.builder().to(phone).body(text).build());
        } catch (RuntimeException ignored) {
            // SMS is best effort
        }
    }

    /** "Your bike can't go out" to the rider using the vehicle. */
    public void vehicleOffRoad(User rider, String assetId, String reason) {
        if (rider == null) return;
        riderNotifier.notify(rider, "Your bike can't go out", reason,
                "/rider/vehicle", "Hello " + rider.getName() + ", vehicle " + assetId + " can't go out: " + reason);
    }

    public void rider(User rider, String title, String body, String route, String smsText) {
        riderNotifier.notify(rider, title, body, route, smsText);
    }
}
