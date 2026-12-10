package shortly.mandmcorp.dev.shortly.model.people;

import java.util.*;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A personnel-file document. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_documents")
public class FileDoc {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String type;
    private String url;
    private String number;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String expiresOn;
    private Long at;
    private String byName;
    /** Set when a newer document of the same type replaces it. */
    private String replacedById;
}
