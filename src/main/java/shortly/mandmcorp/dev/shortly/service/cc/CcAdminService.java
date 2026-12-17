package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.cc.CcArticle;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.ArticleKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;
import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;
import shortly.mandmcorp.dev.shortly.model.cc.CcTemplate;

/** Settings (4.1), knowledge base and templates (4.7). */
@Service
public class CcAdminService {

    private final CcCore core;
    private final MongoTemplate mongo;

    public CcAdminService(CcCore core) {
        this.core = core;
        this.mongo = core.mongo();
    }

    // ---------------- Settings ----------------

    public CcSettings settings() {
        User me = CcAccess.caller();
        core.seed(me.getCompanyId());
        return core.settings(me.getCompanyId());
    }

    public CcSettings saveSettings(CcSettings in) {
        User me = CcAccess.admin("Only HQ changes the contact centre rules.");
        if (in != null) CcRules.withDefaults(in); // fields the form didn't send keep their defaults
        Map<String, String> p = CcRules.settingsProblems(in);
        if (!p.isEmpty()) throw new FieldValidationException(p);
        CcSettings before = core.settings(me.getCompanyId());
        in.setCompanyId(CcCore.key(me.getCompanyId()));
        in.setUpdatedAt(System.currentTimeMillis());
        in.setUpdatedByName(me.getName());
        if (in.getProvider() == null) in.setProvider(before.getProvider());
        mongo.save(in);
        return core.settings(me.getCompanyId());
    }

    // ---------------- Articles ----------------

    public List<CcArticle> articles(String q, String kind) {
        User me = CcAccess.caller();
        core.seed(me.getCompanyId());
        Criteria c = Criteria.where("companyId").is(me.getCompanyId());
        ArticleKind k = CcRules.parseEnum(ArticleKind.class, kind);
        if (k != null) c = c.and("kind").is(k);
        List<CcArticle> all = mongo.find(new Query(c).with(Sort.by("title")), CcArticle.class);
        return CcRules.searchArticles(all, q, CcArticle::getTitle, CcArticle::getTags, CcArticle::getBody);
    }

    public record ArticleInput(String kind, String title, String body, List<String> tags, List<String> forKinds) {}

    public CcArticle createArticle(ArticleInput in) {
        User me = CcAccess.supervisor();
        CcArticle a = CcArticle.builder().companyId(me.getCompanyId()).build();
        fill(a, in, me);
        return mongo.insert(a);
    }

    public CcArticle updateArticle(String id, ArticleInput in) {
        User me = CcAccess.supervisor();
        CcArticle a = article(me, id);
        fill(a, in, me);
        return mongo.save(a);
    }

    public void deleteArticle(String id) {
        User me = CcAccess.supervisor();
        mongo.remove(article(me, id));
    }

    private CcArticle article(User me, String id) {
        CcArticle a = mongo.findById(id, CcArticle.class);
        if (a == null) throw CcAccess.notFound("Article not found");
        CcAccess.requireCompany(me, a.getCompanyId(), "Article");
        return a;
    }

    private void fill(CcArticle a, ArticleInput in, User me) {
        Map<String, String> p = new LinkedHashMap<>();
        ArticleKind k = CcRules.parseEnum(ArticleKind.class, in == null ? null : in.kind());
        if (k == null) p.put("kind", "Choose script, answer or policy.");
        if (in == null || CcRules.blank(in.title())) p.put("title", "Give it a title.");
        else if (in.title().length() > 120) p.put("title", "Keep the title under 120 characters.");
        if (in == null || CcRules.blank(in.body())) p.put("body", "Write the text.");
        if (k != null && k != ArticleKind.SCRIPT && in.forKinds() != null && !in.forKinds().isEmpty())
            p.put("forKinds", "Only scripts are tied to kinds of work.");
        if (in != null && in.forKinds() != null) for (String f : in.forKinds())
            if (CcRules.parseEnum(shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind.class, f) == null) { p.put("forKinds", "Unknown kind of work: " + f); break; }
        if (!p.isEmpty()) throw new FieldValidationException(p);
        a.setKind(k);
        a.setTitle(in.title().trim());
        a.setBody(in.body().trim());
        a.setTags(in.tags() == null ? List.of() : in.tags().stream().filter(t -> !CcRules.blank(t)).map(String::trim).toList());
        a.setForKinds(k == ArticleKind.SCRIPT && in.forKinds() != null ? in.forKinds().stream().map(String::toUpperCase).toList() : null);
        a.setUpdatedAt(System.currentTimeMillis());
        a.setUpdatedByName(me.getName());
    }

    // ---------------- Templates ----------------

    public List<CcTemplate> templates() {
        User me = CcAccess.caller();
        return core.templates(me.getCompanyId());
    }

    public record TemplateInput(String name, String channel, String body, List<String> useFor) {}

    public CcTemplate createTemplate(TemplateInput in) {
        User me = CcAccess.supervisor();
        check(in);
        String id = "tpl-" + UUID.randomUUID().toString().substring(0, 8);
        CcTemplate t = CcTemplate.builder().docId(CcCore.key(me.getCompanyId()) + ":" + id).companyId(me.getCompanyId()).id(id).system(false).build();
        apply(t, in, me);
        return mongo.insert(t);
    }

    public CcTemplate updateTemplate(String id, TemplateInput in) {
        User me = CcAccess.supervisor();
        check(in);
        CcTemplate t = core.template(me.getCompanyId(), id);
        if (t == null) throw CcAccess.notFound("Template not found");
        apply(t, in, me);
        return mongo.save(t);
    }

    public void deleteTemplate(String id) {
        User me = CcAccess.supervisor();
        CcTemplate t = core.template(me.getCompanyId(), id);
        if (t == null) throw CcAccess.notFound("Template not found");
        if (t.isSystem() || CcRules.SYSTEM_TEMPLATES.contains(id)) throw CcAccess.conflict("The system sends this message, so it can't be deleted. Edit it instead.");
        mongo.remove(t);
    }

    private static void check(TemplateInput in) {
        Map<String, String> p = CcRules.templateProblems(in == null ? null : in.name(), in == null ? null : in.channel(), in == null ? null : in.body());
        if (!p.isEmpty()) throw new FieldValidationException(p);
    }

    private static void apply(CcTemplate t, TemplateInput in, User me) {
        t.setName(in.name().trim());
        t.setChannel(CcRules.parseEnum(Channel.class, in.channel()));
        t.setBody(in.body().trim());
        t.setUseFor(in.useFor() == null ? new ArrayList<>() : in.useFor());
        t.setUpdatedAt(System.currentTimeMillis());
        t.setUpdatedByName(me.getName());
    }
}
