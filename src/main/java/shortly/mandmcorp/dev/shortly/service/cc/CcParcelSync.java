package shortly.mandmcorp.dev.shortly.service.cc;

import java.util.List;

import org.springframework.context.event.EventListener;
import org.springframework.data.mongodb.core.mapping.event.AfterSaveEvent;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.AppModule;
import shortly.mandmcorp.dev.shortly.enums.ParcelStatus;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.Parcel;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskKind;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.TaskStatus;
import shortly.mandmcorp.dev.shortly.model.cc.CcTask;
import shortly.mandmcorp.dev.shortly.service.modules.CompanyProductsCache;
import shortly.mandmcorp.dev.shortly.utils.ModuleAccess;
import shortly.mandmcorp.dev.shortly.utils.PickupRules;

/**
 * Keeps the queue in step with parcels (spec 5): creates PRE_DELIVERY, ADDRESS_FIX and FAILED_DELIVERY work
 * and closes work whose reason went away. Runs on every parcel / assignment save, and from the 5-minute job
 * for changes made by updates that don't fire save events. Never fails the save that triggered it.
 */
@Component
@Slf4j
public class CcParcelSync {

    /** Parcels older than this don't get a PRE_DELIVERY call when they're touched (no backfill on deploy). */
    static final long PRE_DELIVERY_WINDOW = 3 * CcRules.DAY;

    private final CcCore core;
    private final CcTaskService tasks;
    private final CompanyProductsCache products;

    public CcParcelSync(CcCore core, CcTaskService tasks, CompanyProductsCache products) {
        this.core = core;
        this.tasks = tasks;
        this.products = products;
    }

    /*
     * Spring can't see the entity type of a Mongo AfterSaveEvent (it isn't kept at runtime), so these
     * listeners get every save of every collection. Take the event untyped and check the entity here;
     * a typed parameter made every other save (users, audit lines on login, ...) fail with a ClassCastException.
     */
    @EventListener
    public void onSaved(AfterSaveEvent<?> e) {
        Object source = e.getSource();
        try {
            if (source instanceof Parcel p) sync(p);
            else if (source instanceof DeliveryAssignments a) failedDeliveries(a);
        } catch (RuntimeException ex) {
            log.warn("Contact centre sync after saving {} failed: {}", source.getClass().getSimpleName(), ex.getMessage());
        }
    }

    /** A return to the sender started: the parcel's open calls to the recipient are closed (RETURNS stage 3). */
    @EventListener
    public void onReturnStarted(shortly.mandmcorp.dev.shortly.service.returns.ReturnService.ReturnStarted e) {
        try {
            if (e.parcelId() == null || !enabled(e.companyId())) return;
            tasks.close(Criteria.where("companyId").is(e.companyId()).and("parcelId").is(e.parcelId()), CcCore.SYSTEM_NAME);
        } catch (RuntimeException ex) {
            log.warn("Closing contact centre work for returning parcel {} failed: {}", e.parcelId(), ex.getMessage());
        }
    }

    boolean enabled(String companyId) {
        return ModuleAccess.products(companyId == null ? null : products.products(companyId)).contains(AppModule.CONTACT_CENTRE);
    }

    public void sync(Parcel p) {
        if (p == null || p.getParcelId() == null || !enabled(p.getCompanyId())) return;
        String company = p.getCompanyId();
        long now = System.currentTimeMillis();
        boolean finished = p.isDelivered() || PickupRules.collectedAtCounter(p) || p.getParcelStatus() == ParcelStatus.REVERSED;
        if (finished) {
            tasks.closeForParcel(company, p.getParcelId(), List.of(TaskKind.PRE_DELIVERY, TaskKind.ADDRESS_FIX, TaskKind.STORAGE_REMINDER,
                    TaskKind.FAILED_DELIVERY), null, CcCore.SYSTEM_NAME);
            if (p.getParcelStatus() == ParcelStatus.REVERSED) tasks.close(Criteria.where("companyId").is(company).and("parcelId").is(p.getParcelId()), CcCore.SYSTEM_NAME);
            return;
        }
        if (p.getReceiverLatitude() != null) tasks.closeForParcel(company, p.getParcelId(), List.of(TaskKind.ADDRESS_FIX), null, CcCore.SYSTEM_NAME);
        String phone = CcRules.normPhone(p.getRecieverPhoneNumber());
        if (phone == null) return;
        if (!p.isHasCalled() && p.getCreatedAt() != null && now - p.getCreatedAt() < PRE_DELIVERY_WINDOW) {
            tasks.add(base(p, TaskKind.PRE_DELIVERY, "New parcel: confirm delivery or pickup", "PRE_DELIVERY:" + p.getParcelId()));
        }
        if (p.isHomeDelivery() && p.isHasCalled() && p.getReceiverLatitude() == null) {
            tasks.add(base(p, TaskKind.ADDRESS_FIX, "Home delivery without a map pin", "ADDRESS_FIX:" + p.getParcelId() + ":called"));
        }
    }

    void failedDeliveries(DeliveryAssignments a) {
        if (a == null || a.getParcels() == null || !enabled(a.getCompanyId())) return;
        for (ParcelInfo pi : a.getParcels()) {
            if (!pi.isReturned() || pi.isDelivered()) continue;
            Parcel p = core.parcel(pi.getParcelId());
            if (p == null || p.isDelivered() || PickupRules.collectedAtCounter(p)) continue;
            String rider = a.getRiderInfo() == null ? "Rider" : "Rider " + CcCore.firstName(a.getRiderInfo().getRiderName());
            String reason = rider + ": " + (CcRules.blank(a.getReturnReason()) ? "couldn't deliver" : a.getReturnReason().trim());
            tasks.add(base(p, TaskKind.FAILED_DELIVERY, reason, "FAILED_DELIVERY:" + a.getAssignmentId() + ":" + p.getParcelId()));
        }
    }

    CcTask base(Parcel p, TaskKind kind, String reason, String sourceKey) {
        String alt = CcRules.normPhone(p.getAlternativePhoneNumber());
        return CcTask.builder().companyId(p.getCompanyId()).kind(kind).status(TaskStatus.OPEN).parcelId(p.getParcelId())
                .customerName(p.getReceiverName()).phone(CcRules.normPhone(p.getRecieverPhoneNumber()))
                .altPhone(alt != null && !alt.equals(CcRules.normPhone(p.getRecieverPhoneNumber())) ? alt : null)
                .officeId(p.getOfficeId()).reason(reason).codAmount(CcTaskService.codOf(p)).sourceKey(sourceKey).build();
    }
}
