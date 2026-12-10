package shortly.mandmcorp.dev.shortly.model.people;

import java.util.*;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Tombstone left when an archived file past retention is securely disposed of. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_disposals")
public class Disposal {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String staffNo;
    private String name;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String startDate;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String finalDay;
    private Long disposedAt;
    private String approvedByName;
}
