package shortly.mandmcorp.dev.shortly.service.tracking;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.dto.response.RiderTrackResponse;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderDevice;
import shortly.mandmcorp.dev.shortly.model.fleet.RiderLocationPoint;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

/** Part L2/L3 of the rider app: phone GPS points and push-notification devices. */
@Service
@RequiredArgsConstructor
@Slf4j
public class PhoneLocationService {

    public static final int MAX_POINTS = 200;
    private static final long MAX_AGE_MS = 7L * 24 * 3_600_000;
    private static final long MAX_AHEAD_MS = 5L * 60_000;
    static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    private final MongoTemplate mongo;

    /** Stores a batch from the rider app. Duplicates (same rider and fix time) and out-of-range times are skipped. */
    @PreAuthorize("hasRole('RIDER')")
    public int store(FleetRequests.LocationBatch batch) {
        User rider = CurrentUser.get();
        if (batch == null || batch.getPoints() == null) throw bad("points is required");
        if (batch.getPoints().size() > MAX_POINTS) throw bad("At most " + MAX_POINTS + " points per call");
        long now = System.currentTimeMillis();
        List<RiderLocationPoint> docs = new ArrayList<>();
        for (FleetRequests.LocationPoint p : batch.getPoints()) {
            if (p == null || p.getLat() == null || p.getLng() == null || p.getAt() == null
                    || Math.abs(p.getLat()) > 90 || Math.abs(p.getLng()) > 180) {
                throw bad("Each point needs lat, lng and at");
            }
            if (p.getAt() < now - MAX_AGE_MS || p.getAt() > now + MAX_AHEAD_MS) continue;
            docs.add(RiderLocationPoint.builder()
                    .id(rider.getUserId() + "_" + p.getAt())
                    .riderId(rider.getUserId())
                    .companyId(rider.getCompanyId())
                    .lat(p.getLat())
                    .lng(p.getLng())
                    .accuracy(p.getAccuracy())
                    .speed(p.getSpeed())
                    .heading(p.getHeading())
                    .at(p.getAt())
                    .atDate(new Date(p.getAt()))
                    .receivedAt(now)
                    .build());
        }
        if (docs.isEmpty()) return 0;
        BulkOperations ops = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, RiderLocationPoint.class);
        ops.insert(docs);
        try {
            return ops.execute().getInsertedCount();
        } catch (DuplicateKeyException | org.springframework.data.mongodb.BulkOperationException e) {
            // Resent points: the new ones were inserted, duplicates ignored.
            return 0;
        }
    }

    /** The rider's newest phone fix, or null. */
    public RiderLocationPoint latest(String riderId) {
        return mongo.findOne(new Query(Criteria.where("riderId").is(riderId)).with(Sort.by(Sort.Direction.DESC, "at")), RiderLocationPoint.class);
    }

    /** Phone points in [from, to] as track points, oldest first. */
    public List<RiderTrackResponse.TrackPoint> track(String riderId, long from, long to) {
        List<RiderLocationPoint> pts = mongo.find(new Query(Criteria.where("riderId").is(riderId).and("at").gte(from).lte(to))
                .with(Sort.by(Sort.Direction.ASC, "at")).limit(20_000), RiderLocationPoint.class);
        List<RiderTrackResponse.TrackPoint> out = new ArrayList<>(pts.size());
        for (RiderLocationPoint p : pts) out.add(toTrackPoint(p));
        return out;
    }

    public static RiderTrackResponse.TrackPoint toTrackPoint(RiderLocationPoint p) {
        return RiderTrackResponse.TrackPoint.builder()
                .lat(p.getLat())
                .lng(p.getLng())
                .speed(p.getSpeed())
                .direction(p.getHeading())
                .gpsTime(UTC_TIME.format(Instant.ofEpochMilli(p.getAt())))
                .build();
    }

    // ---- Devices (push) ----

    @PreAuthorize("hasRole('RIDER')")
    public RiderDevice registerDevice(FleetRequests.DeviceBody b) {
        User rider = CurrentUser.get();
        if (b == null || b.getToken() == null || b.getToken().isBlank()) throw bad("token is required");
        long now = System.currentTimeMillis();
        String token = b.getToken().trim();
        // Upsert keyed by token: a token that belonged to another rider moves to this one.
        mongo.upsert(new Query(Criteria.where("_id").is(token)),
                new Update().set("riderId", rider.getUserId())
                        .set("platform", b.getPlatform() == null ? "android" : b.getPlatform())
                        .set("appVersion", b.getAppVersion())
                        .set("updatedAt", now)
                        .setOnInsert("registeredAt", now),
                RiderDevice.class);
        return mongo.findById(token, RiderDevice.class);
    }

    @PreAuthorize("hasRole('RIDER')")
    public void removeDevice(String token) {
        User rider = CurrentUser.get();
        mongo.remove(new Query(Criteria.where("_id").is(token).and("riderId").is(rider.getUserId())), RiderDevice.class);
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
