package shortly.mandmcorp.dev.shortly.service.people;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.model.people.EpochDay;
import shortly.mandmcorp.dev.shortly.model.people.Exit;
import tools.jackson.databind.json.JsonMapper;

class EpochDayTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void datesGoOutAsEpochMsAndComeInAsEither() throws Exception {
        long ms = EpochDay.Days.toMs("2026-12-11");
        assertEquals(1796947200000L, ms); // 2026-12-11T00:00Z (Accra is UTC+0)
        Exit x = Exit.builder().noticeOn("2026-12-01").finalDay("2026-12-11").status("OPEN").build();
        String out = json.writeValueAsString(x);
        assertTrue(out.contains("\"finalDay\":1796947200000"), out);
        assertEquals("2026-12-11", json.readValue("{\"finalDay\":1796947200000}", Exit.class).getFinalDay());
        assertEquals("2026-12-11", json.readValue("{\"finalDay\":1796990400000}", Exit.class).getFinalDay(), "midday still the same day");
        assertEquals("2026-12-11", json.readValue("{\"finalDay\":\"2026-12-11\"}", Exit.class).getFinalDay());
        assertEquals("2026-12-11", json.readValue("{\"finalDay\":\"2026-12-11T10:00:00Z\"}", Exit.class).getFinalDay());
        assertNull(json.readValue("{\"finalDay\":null}", Exit.class).getFinalDay());
        assertEquals("not a date", json.readValue("{\"finalDay\":\"not a date\"}", Exit.class).getFinalDay(), "left for validation");
    }
}
