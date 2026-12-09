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
@Document(collection = "people_retaliation_watch")
public class RetaliationWatch {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String employeeName;
    private String officeId;
    private String action;
    private String detail;
    private String byName;
    private Long at;
    private String grievanceRef;
    private Long grievanceAt;
    private String status;
    private String reviewNote;
    private String reviewedByName;
    private Long reviewedAt;
}
