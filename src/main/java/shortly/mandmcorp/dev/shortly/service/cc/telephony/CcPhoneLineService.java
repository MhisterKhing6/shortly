package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.Office;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcCall;
import shortly.mandmcorp.dev.shortly.model.cc.CcPhoneLine;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.service.cc.CcAccess;
import shortly.mandmcorp.dev.shortly.service.cc.CcCore;
import shortly.mandmcorp.dev.shortly.service.cc.CcRules;

/** Station phone numbers (telephony spec 8.2). Only HQ manages them. */
@Service
public class CcPhoneLineService {

    static final String HQ_ONLY = "Only HQ manages station numbers.";

    private final CcCore core;
    private final MongoTemplate mongo;

    public CcPhoneLineService(CcCore core) {
        this.core = core;
        this.mongo = core.mongo();
    }

    public List<CcPhoneLine> list() {
        User me = CcAccess.admin(HQ_ONLY);
        return mongo.find(new Query(Criteria.where("companyId").is(me.getCompanyId())).with(Sort.by("officeName", "label")), CcPhoneLine.class);
    }

    public record LineInput(String officeId, String number, String label, Boolean inboundEnabled, Boolean outboundEnabled,
                            Boolean isDefault, Map<String, CcSettings.Hours> hours, String closedMessage, Boolean menuEnabled) {}

    public CcPhoneLine create(LineInput in) {
        User me = CcAccess.admin(HQ_ONLY);
        CcPhoneLine l = CcPhoneLine.builder().companyId(me.getCompanyId()).provider(core.settings(me.getCompanyId()).getProvider())
                .inboundEnabled(true).outboundEnabled(true).build();
        apply(me, l, in, true);
        boolean stationHasMain = mongo.exists(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("officeId").is(l.getOfficeId())
                .and("isDefault").is(true)), CcPhoneLine.class);
        if (!stationHasMain && l.isOutboundEnabled()) l.setDefault(true);
        l = mongo.insert(l);
        if (l.isDefault()) clearOtherMains(l);
        return l;
    }

    public CcPhoneLine update(String id, LineInput in) {
        User me = CcAccess.admin(HQ_ONLY);
        CcPhoneLine l = get(me, id);
        String oldOffice = l.getOfficeId();
        boolean wasMain = l.isDefault();
        apply(me, l, in, false);
        if (!Objects.equals(oldOffice, l.getOfficeId()) && live(l.getId())) throw CcAccess.conflict("A call is live on this number. Try again when it ends.");
        mongo.save(l);
        if (l.isDefault()) clearOtherMains(l);
        if (wasMain && (!l.isDefault() || !Objects.equals(oldOffice, l.getOfficeId()))) promoteMain(me.getCompanyId(), oldOffice, l.getId());
        if (!Objects.equals(oldOffice, l.getOfficeId()) && !l.isDefault() && l.isOutboundEnabled()) {
            boolean hasMain = mongo.exists(new Query(Criteria.where("companyId").is(me.getCompanyId()).and("officeId").is(l.getOfficeId()).and("isDefault").is(true)), CcPhoneLine.class);
            if (!hasMain) { l.setDefault(true); mongo.save(l); }
        }
        return l;
    }

    public void delete(String id) {
        User me = CcAccess.admin(HQ_ONLY);
        CcPhoneLine l = get(me, id);
        if (live(id)) throw CcAccess.conflict("A call is live on this number. Try again when it ends.");
        mongo.remove(l);
        if (l.isDefault()) promoteMain(me.getCompanyId(), l.getOfficeId(), id);
    }

    private void apply(User me, CcPhoneLine l, LineInput in, boolean creating) {
        if (in == null) throw new FieldValidationException("number", "Enter the number.");
        String office = in.officeId() != null ? in.officeId() : l.getOfficeId();
        String number = in.number() != null ? in.number() : l.getNumber();
        String label = in.label() != null ? in.label() : l.getLabel();
        boolean outbound = in.outboundEnabled() != null ? in.outboundEnabled() : l.isOutboundEnabled();
        boolean main = in.isDefault() != null ? in.isDefault() : l.isDefault();
        String e164 = CcRules.e164(number);
        boolean taken = e164 != null && mongo.exists(new Query(Criteria.where("number").is(e164).and("_id").ne(l.getId())), CcPhoneLine.class);
        Map<String, String> p = CcRules.lineProblems(number, label, main, outbound, taken, office);
        if (in.hours() != null) in.hours().forEach((day, h) -> {
            if (h == null) return;
            try { java.time.DayOfWeek.valueOf(day); } catch (IllegalArgumentException e) { p.put("hours", "Use weekday names such as MONDAY."); }
            if (!CcRules.validHhmm(h.getStart()) || !CcRules.validHhmm(h.getEnd()) || h.getEnd().compareTo(h.getStart()) <= 0)
                p.put("hours." + day, "Use times like 08:00 to 19:00.");
        });
        Office o = office == null ? null : core.office(office);
        if (office != null && (o == null || !Objects.equals(o.getCompanyId(), me.getCompanyId()))) p.put("officeId", "Station not found.");
        if (!p.isEmpty()) throw new FieldValidationException(p);
        l.setOfficeId(office);
        l.setOfficeName(o.getName());
        l.setNumber(e164);
        l.setLabel(label.trim());
        l.setOutboundEnabled(outbound);
        l.setDefault(main);
        if (in.inboundEnabled() != null) l.setInboundEnabled(in.inboundEnabled());
        if (in.hours() != null || creating) l.setHours(in.hours() == null || in.hours().isEmpty() ? null : in.hours());
        if (in.closedMessage() != null) l.setClosedMessage(CcRules.blank(in.closedMessage()) ? null : in.closedMessage().trim());
        if (in.menuEnabled() != null) l.setMenuEnabled(in.menuEnabled());
        l.setUpdatedAt(System.currentTimeMillis());
    }

    private void clearOtherMains(CcPhoneLine l) {
        mongo.updateMulti(new Query(Criteria.where("companyId").is(l.getCompanyId()).and("officeId").is(l.getOfficeId()).and("_id").ne(l.getId())),
                new Update().set("isDefault", false), CcPhoneLine.class);
    }

    /** Moves "main number" to another of the station's outgoing numbers. */
    private void promoteMain(String companyId, String officeId, String exceptId) {
        CcPhoneLine next = mongo.findOne(new Query(Criteria.where("companyId").is(companyId).and("officeId").is(officeId)
                .and("outboundEnabled").is(true).and("_id").ne(exceptId)).with(Sort.by("label")), CcPhoneLine.class);
        if (next != null) {
            next.setDefault(true);
            mongo.save(next);
        }
    }

    private boolean live(String lineId) {
        return mongo.exists(new Query(Criteria.where("lineId").is(lineId).and("status").in(CcRules.LIVE_STATUSES)), CcCall.class);
    }

    private CcPhoneLine get(User me, String id) {
        CcPhoneLine l = mongo.findById(id, CcPhoneLine.class);
        if (l == null) throw CcAccess.notFound("Number not found");
        CcAccess.requireCompany(me, l.getCompanyId(), "Number");
        return l;
    }

    // ---------------- Used by calls ----------------

    public List<CcPhoneLine> stationLines(String companyId, String officeId) {
        return mongo.find(new Query(Criteria.where("companyId").is(companyId).and("officeId").is(officeId)), CcPhoneLine.class);
    }

    public CcPhoneLine byNumber(String number) {
        String e = CcRules.e164(number);
        return e == null ? null : mongo.findOne(new Query(Criteria.where("number").is(e)), CcPhoneLine.class);
    }
}
