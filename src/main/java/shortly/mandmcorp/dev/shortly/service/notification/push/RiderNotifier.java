package shortly.mandmcorp.dev.shortly.service.notification.push;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderDevice;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationInterface;
import shortly.mandmcorp.dev.shortly.service.notification.NotificationRequestTemplate;

/**
 * Tells a rider something: by push when they have a registered phone and Firebase is configured,
 * otherwise (or if every push fails) by SMS. Runs in the background.
 */
@Service
@Slf4j
public class RiderNotifier {

    private final FcmPushService push;
    private final MongoTemplate mongo;
    private final NotificationInterface sms;

    public RiderNotifier(FcmPushService push, MongoTemplate mongo, @Qualifier("smsNotification") NotificationInterface sms) {
        this.push = push;
        this.mongo = mongo;
        this.sms = sms;
    }

    /**
     * @param route   rider-app screen to open, must start with /rider/
     * @param smsText SMS sent when push isn't possible; null = no SMS fallback
     */
    @Async("taskExecutor")
    public void notify(User rider, String title, String body, String route, String smsText) {
        if (rider == null) return;
        boolean delivered = false;
        if (push.enabled()) {
            List<RiderDevice> devices = mongo.find(new Query(Criteria.where("riderId").is(rider.getUserId())), RiderDevice.class);
            for (RiderDevice d : devices) {
                FcmPushService.Result r = push.send(d.getToken(), title, body, Map.of("route", route));
                if (r == FcmPushService.Result.SENT) delivered = true;
                if (r == FcmPushService.Result.INVALID_TOKEN) {
                    mongo.remove(new Query(Criteria.where("_id").is(d.getToken())), RiderDevice.class);
                    log.info("Removed unregistered push token for rider {}", rider.getUserId());
                }
            }
        }
        if (!delivered && smsText != null && rider.getPhoneNumber() != null) {
            sms.send(NotificationRequestTemplate.builder().to(rider.getPhoneNumber()).body(smsText).build());
        }
    }
}
