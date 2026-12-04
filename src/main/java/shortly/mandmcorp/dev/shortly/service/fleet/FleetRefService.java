package shortly.mandmcorp.dev.shortly.service.fleet;

import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.Counter;

/** Sequential per-company references: DF-0001, WO-0001, IN-0001. */
@Service
@RequiredArgsConstructor
public class FleetRefService {

    private final MongoTemplate mongoTemplate;

    public String next(String prefix, String companyId) {
        String key = "fleet_" + prefix + "_" + (companyId == null ? "default" : companyId);
        Counter c = mongoTemplate.findAndModify(
                new Query(Criteria.where("_id").is(key)),
                new Update().inc("seq", 1),
                FindAndModifyOptions.options().upsert(true).returnNew(true),
                Counter.class);
        long seq = c == null ? 1 : c.getSeq();
        return String.format("%s-%04d", prefix, seq);
    }
}
