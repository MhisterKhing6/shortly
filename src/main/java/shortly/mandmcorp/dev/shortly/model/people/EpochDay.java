package shortly.mandmcorp.dev.shortly.model.people;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import com.fasterxml.jackson.annotation.JacksonAnnotationsInside;

import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonSerialize;

/**
 * A date-only HR field, stored as yyyy-mm-dd but exchanged with the app as epoch milliseconds
 * (start of that day, Africa/Accra), as the spec asks. Input may be epoch ms or yyyy-mm-dd.
 * Attendance dates and leave from/to are NOT annotated: they stay yyyy-mm-dd.
 */
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.METHOD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@JacksonAnnotationsInside
@JsonSerialize(using = EpochDay.Ser.class)
@JsonDeserialize(using = EpochDay.Des.class)
public @interface EpochDay {

    /** Conversions between yyyy-mm-dd and epoch ms (start of day, Africa/Accra). */
    final class Days {
        static final ZoneId ZONE = ZoneId.of("Africa/Accra");

        private Days() {}

        /** yyyy-mm-dd → epoch ms at the start of that day in Accra; null if blank or unparseable. */
        public static Long toMs(String day) {
            if (day == null || day.isBlank()) return null;
            try {
                return LocalDate.parse(day.trim()).atStartOfDay(ZONE).toInstant().toEpochMilli();
            } catch (RuntimeException e) {
                return null;
            }
        }

        /** epoch ms → yyyy-mm-dd in Accra. */
        public static String toDay(long ms) {
            return Instant.ofEpochMilli(ms).atZone(ZONE).toLocalDate().toString();
        }
    }

    class Ser extends ValueSerializer<String> {
        @Override
        public void serialize(String value, JsonGenerator gen, SerializationContext ctx) {
            Long ms = Days.toMs(value);
            if (ms == null) gen.writeNull();
            else gen.writeNumber(ms);
        }
    }

    class Des extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser p, DeserializationContext ctx) {
            JsonToken t = p.currentToken();
            if (t == JsonToken.VALUE_NUMBER_INT || t == JsonToken.VALUE_NUMBER_FLOAT) return Days.toDay(p.getLongValue());
            if (t == JsonToken.VALUE_NULL) return null;
            String s = p.getValueAsString();
            if (s == null || s.isBlank()) return null;
            s = s.trim();
            if (s.matches("^-?\\d{9,}$")) return Days.toDay(Long.parseLong(s));
            if (s.length() >= 10 && s.charAt(4) == '-' && s.charAt(7) == '-') {
                try {
                    if (s.length() > 10) return Instant.parse(s).atZone(Days.ZONE).toLocalDate().toString();
                    return LocalDate.parse(s).toString();
                } catch (RuntimeException ignored) {
                    // left as typed: the service's validation reports it under the field
                }
            }
            return s;
        }
    }
}
