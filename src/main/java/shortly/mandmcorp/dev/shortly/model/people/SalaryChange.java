package shortly.mandmcorp.dev.shortly.model.people;

import java.util.*;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;


@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_salary_changes")
public class SalaryChange {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private Long at;
    @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String effectiveOn;
    private Double from;
    private Double to;
    private Double allowancesFrom;
    private Double allowancesTo;
    private String reason;
    private String approvedByName;
}
