package shortly.mandmcorp.dev.shortly.service.people;

import java.util.List;
import java.util.Objects;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.PeopleRequests;
import shortly.mandmcorp.dev.shortly.model.people.CriticalRole;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Movement;

/** Part K critical roles (HR-026) with round-2 backup tests. */
@Service
@RequiredArgsConstructor
public class SuccessionService {

    private final MongoTemplate mongo;
    private final PeopleAccess access;
    private final PeopleCore core;
    private final EmployeeService employees;

    public List<CriticalRole> list(String officeId) {
        PeopleAccess.Caller c = access.staff();
        Criteria cr = PeopleAccess.company(c);
        String office = access.officeFilter(c, officeId);
        if (office != null) cr.and("officeId").is(office);
        List<CriticalRole> out = mongo.find(new Query(cr), CriticalRole.class);
        out.forEach(this::readiness);
        return out;
    }

    CriticalRole readiness(CriticalRole r) {
        Employee holder = core.employee(r.getHolderId());
        if (holder != null) {
            r.setHolderRole(holder.getRole());
            r.setHolderName(holder.getName());
        }
        Employee backup = r.getBackupId() == null ? null : core.employee(r.getBackupId());
        r.setBackupName(backup == null ? null : backup.getName());
        var office = core.office(r.getOfficeId());
        r.setOfficeName(office == null ? null : office.getName());
        r.setReadiness(PeopleRules.backupReadiness(r.getHolderRole(), r.getBackupId() == null ? java.util.Map.of() : core.training(r.getBackupId()),
                PeopleRules.today(), r.getBackupId() != null));
        return r;
    }

    public CriticalRole create(PeopleRequests.CriticalRoleBody b) {
        PeopleAccess.Caller c = access.staff();
        CriticalRole r = CriticalRole.builder().companyId(c.companyId()).build();
        apply(c, r, b, true);
        return readiness(mongo.insert(r));
    }

    public CriticalRole update(String id, PeopleRequests.CriticalRoleBody b) {
        PeopleAccess.Caller c = access.staff();
        CriticalRole r = role(c, id);
        apply(c, r, b, false);
        return readiness(mongo.save(r));
    }

    private void apply(PeopleAccess.Caller c, CriticalRole r, PeopleRequests.CriticalRoleBody b, boolean create) {
        if (b == null) throw PeopleAccess.badRequest("Send the role details.");
        if (b.getTitle() != null) r.setTitle(b.getTitle().trim());
        if (PeopleRules.blank(r.getTitle())) throw PeopleAccess.bad("title", "Name the role");
        if (b.getHolderId() != null || create) {
            if (PeopleRules.blank(b.getHolderId())) throw PeopleAccess.bad("holderId", "Choose who holds the role");
            Employee holder = employees.visible(c, b.getHolderId());
            r.setHolderId(holder.getId());
            r.setHolderRole(holder.getRole());
            r.setOfficeId(holder.getOfficeId());
        }
        if (b.getBackupId() != null) {
            if (b.getBackupId().isBlank()) r.setBackupId(null);
            else {
                if (b.getBackupId().equals(r.getHolderId())) throw PeopleAccess.bad("backupId", "The backup can't be the holder");
                r.setBackupId(employees.visible(c, b.getBackupId()).getId());
            }
        }
        if (b.getCriticalTasks() != null) r.setCriticalTasks(b.getCriticalTasks());
    }

    private CriticalRole role(PeopleAccess.Caller c, String id) {
        CriticalRole r = mongo.findById(id, CriticalRole.class);
        PeopleAccess.requireStation(c, r != null, r == null ? null : r.getCompanyId(), "Critical role", r == null ? null : r.getOfficeId());
        return r;
    }

    public CriticalRole review(String id) {
        PeopleAccess.Caller c = access.staff();
        CriticalRole r = role(c, id);
        r.setLastReviewedAt(System.currentTimeMillis());
        r.setLastReviewedByName(c.name());
        return readiness(mongo.save(r));
    }

    public CriticalRole test(String id, PeopleRequests.BackupTestBody b) {
        PeopleAccess.Caller c = access.staff();
        CriticalRole r = role(c, id);
        if (r.getBackupId() == null) throw PeopleAccess.badRequest("Name a backup before recording a test.");
        if (b == null || (!"READY".equals(b.getResult()) && !"NEEDS_WORK".equals(b.getResult()))) throw PeopleAccess.bad("result", "Choose ready or needs work");
        if (PeopleRules.blank(b.getNote())) throw PeopleAccess.bad("note", "Say how the backup did");
        long at = b.getAt() != null ? Math.min(b.getAt(), System.currentTimeMillis()) : System.currentTimeMillis();
        record(r, b.getResult(), b.getNote().trim(), c.name(), b.getMovementId(), at);
        return readiness(r);
    }

    private void record(CriticalRole r, String result, String note, String byName, String movementId, long at) {
        r.setLastTestedAt(at);
        r.setLastTest(CriticalRole.Test.builder().result(result).note(note).byName(byName).movementId(movementId).at(at).build());
        mongo.save(r);
        core.timeline(core.employee(r.getBackupId()), "Backup test for " + r.getTitle() + ": " + result.toLowerCase().replace('_', ' '), byName);
    }

    /** An ACTING move completed by the named backup of a critical role counts as a READY test. */
    public void autoTestFromActing(Employee e, Movement m, String byName) {
        for (CriticalRole r : mongo.find(new Query(Criteria.where("backupId").is(e.getId())), CriticalRole.class)) {
            record(r, "READY", "Acted in the role (move " + m.getId() + ")", byName, m.getId(), System.currentTimeMillis());
        }
    }
}
