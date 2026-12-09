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
@Document(collection = "people_attendance_reports")
public class AttendanceReport {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String officeId;
    private String date;
    private String kind;
    private String reason;
    private String expectedAt;
    private Long at;
    private Long withdrawnAt;

    public View view() { return new View(date, kind, reason, expectedAt, at); }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class View { private String date; private String kind; private String reason; private String expectedAt; private Long at; }
}
