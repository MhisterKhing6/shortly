package shortly.mandmcorp.dev.shortly.service.cc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.mapping.event.AfterSaveEvent;

import shortly.mandmcorp.dev.shortly.model.UserAction;
import shortly.mandmcorp.dev.shortly.service.modules.CompanyProductsCache;

/** Mongo save events reach this listener for every collection; others must pass through untouched. */
class CcParcelSyncEventTest {

    @Test
    void ignoresSavesOfOtherEntities() {
        CcCore core = mock(CcCore.class);
        CcTaskService tasks = mock(CcTaskService.class);
        CompanyProductsCache products = mock(CompanyProductsCache.class);
        CcParcelSync sync = new CcParcelSync(core, tasks, products);

        assertDoesNotThrow(() -> sync.onSaved(new AfterSaveEvent<>(new UserAction(), new Document(), "user-actions")));
        verifyNoInteractions(core, tasks, products);
    }
}
