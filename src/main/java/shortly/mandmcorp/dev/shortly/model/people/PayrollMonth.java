package shortly.mandmcorp.dev.shortly.model.people;

import java.util.*;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A payroll month sent to payroll (closed): adjustments for it are locked. id = companyKey + "_" + month. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "people_payroll_months")
public class PayrollMonth {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String month;
    private Long closedAt;
    private String closedByName;
}
