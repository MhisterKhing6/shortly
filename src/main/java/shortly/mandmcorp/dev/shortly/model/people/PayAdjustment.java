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
@Document(collection = "people_pay_adjustments")
public class PayAdjustment {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String month;
    private String kind;
    private Double amount;
    private Double hours;
    private String reason;
    private String evidenceUrl;
    private String approvedByName;
    private Long at;
    private Long reversedAt;
    private String reversedByName;
}
