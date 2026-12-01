package shortly.mandmcorp.dev.shortly.service.notification.sms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class BulkSmsNormaliseTest {

    @Test
    void ghanaFormsBecomePlus233() {
        assertEquals("+233241234567", BulkSmsService.normalise("0241234567"));
        assertEquals("+233241234567", BulkSmsService.normalise("233241234567"));
        assertEquals("+233241234567", BulkSmsService.normalise("+233 24 123 4567"));
        assertEquals("+233241234567", BulkSmsService.normalise("241234567"));
    }

    @Test
    void otherCountriesKeepTheirCode() {
        assertEquals("+2348031234567", BulkSmsService.normalise("+2348031234567"));
    }

    @Test
    void rejectsJunk() {
        assertNull(BulkSmsService.normalise(""));
        assertNull(BulkSmsService.normalise("abc"));
        assertNull(BulkSmsService.normalise("024123"));
        assertNull(BulkSmsService.normalise("+23324123456"));
    }
}
