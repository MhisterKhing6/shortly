package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.util.List;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.StorageRole;
import shortly.mandmcorp.dev.shortly.model.storage.StorageStaff;

/**
 * Keeps company admins' Staff entries in line with the rule that a company admin is always a storage ADMIN
 * (section 2.3). Run when Storage is switched on for a company and from the module migration. It only adds
 * ADMIN (and switches the entry back on) for company admins; other people's entries and roles are left alone.
 */
@Component
public class StorageAdminGrant {

    private final MongoTemplate mongo;

    public StorageAdminGrant(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /** Staff entries of the company's admins that were missing storage ADMIN or were switched off; returns how many were fixed. */
    public long repair(String companyId) {
        if (companyId == null) return 0;
        List<String> adminIds = mongo.find(new Query(Criteria.where("companyId").is(companyId)
                        .and("role").in(UserRole.ADMIN.name(), UserRole.SUPERADMIN.name())), User.class)
                .stream().map(User::getUserId).toList();
        if (adminIds.isEmpty()) return 0;
        Query q = new Query(new Criteria().andOperator(
                Criteria.where("companyId").is(companyId).and("userId").in(adminIds),
                new Criteria().orOperator(Criteria.where("roles").ne(StorageRole.ADMIN.name()), Criteria.where("active").is(false))));
        Update u = new Update().addToSet("roles", StorageRole.ADMIN.name()).set("active", true).set("updatedAt", System.currentTimeMillis());
        return mongo.updateMulti(q, u, StorageStaff.class).getModifiedCount();
    }
}
