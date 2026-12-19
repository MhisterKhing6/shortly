package shortly.mandmcorp.dev.shortly.service.storagehub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PhotoKind;

class StoragePhotoKindTest {

    @Test
    void kindSentInAddressAndFormIsAccepted() {
        assertEquals(PhotoKind.OVERALL, StoragePhotoService.parseKind("OVERALL,OVERALL"));
    }

    @Test
    void singleKindAnyCase() {
        assertEquals(PhotoKind.DAMAGE, StoragePhotoService.parseKind(" damage "));
    }

    @Test
    void missingKindIsOverall() {
        assertEquals(PhotoKind.OVERALL, StoragePhotoService.parseKind(null));
        assertEquals(PhotoKind.OVERALL, StoragePhotoService.parseKind(""));
    }

    @Test
    void unknownOrConflictingKindsAreRefused() {
        assertThrows(FieldValidationException.class, () -> StoragePhotoService.parseKind("SELFIE"));
        assertThrows(FieldValidationException.class, () -> StoragePhotoService.parseKind("OVERALL,DAMAGE"));
    }
}
