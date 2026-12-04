package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.model.fleet.VehicleEvent;

/** Writes and reads the per-vehicle history log (Part C "events"). */
@Service
@RequiredArgsConstructor
public class FleetEventService {

    private final MongoTemplate mongoTemplate;

    public void add(Vehicle v, EventKind kind, String text, String byId, String byName) {
        add(v, kind, text, byId, byName, null);
    }

    public void add(Vehicle v, EventKind kind, String text, String byId, String byName, VehicleStatus toStatus) {
        if (v == null) return;
        mongoTemplate.insert(VehicleEvent.builder()
                .vehicleId(v.getId())
                .companyId(v.getCompanyId())
                .at(System.currentTimeMillis())
                .kind(kind)
                .text(text)
                .byId(byId)
                .byName(byName)
                .toStatus(toStatus)
                .build());
    }

    public List<VehicleEvent> latest(String vehicleId, int limit) {
        return mongoTemplate.find(new Query(Criteria.where("vehicleId").is(vehicleId))
                .with(Sort.by(Sort.Direction.DESC, "at")).limit(limit), VehicleEvent.class);
    }

    /** STATUS events of these vehicles up to {@code to}, oldest first (downtime reporting). */
    public List<VehicleEvent> statusEvents(List<String> vehicleIds, long to) {
        return mongoTemplate.find(new Query(Criteria.where("vehicleId").in(vehicleIds)
                .and("kind").is(EventKind.STATUS).and("toStatus").ne(null).and("at").lt(to))
                .with(Sort.by(Sort.Direction.ASC, "at")), VehicleEvent.class);
    }
}
