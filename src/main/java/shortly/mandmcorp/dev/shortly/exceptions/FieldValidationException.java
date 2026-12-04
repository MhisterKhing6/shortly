package shortly.mandmcorp.dev.shortly.exceptions;

import java.util.LinkedHashMap;
import java.util.Map;

/** 400 whose data maps form fields to messages: {"message": "...", "data": {"field": "message"}}. */
public class FieldValidationException extends RuntimeException {
    private final Map<String, String> fields;

    public FieldValidationException(Map<String, String> fields) {
        super(fields.isEmpty() ? "Check the form" : fields.values().iterator().next());
        this.fields = new LinkedHashMap<>(fields);
    }

    public FieldValidationException(String field, String message) {
        this(Map.of(field, message));
    }

    public Map<String, String> getFields() {
        return fields;
    }
}
