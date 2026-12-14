package shortly.mandmcorp.dev.shortly.service.people;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.User;

class PeopleGateTest {

    @Test
    void disabledGateAllowsWorkWithoutReadingOrWritingHrRecords() {
        // A disabled gate must work without an HR data source.
        PeopleGate gate = new PeopleGate(null);
        User rider = User.builder().userId("rider-1").build();

        assertNull(gate.availability(rider));
        assertEquals(new PeopleGate.Result(false, List.of()), gate.check(rider, null, "Front desk"));
    }
}
