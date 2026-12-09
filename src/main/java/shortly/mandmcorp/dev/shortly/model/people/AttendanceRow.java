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
@Document(collection = "people_attendance")
public class AttendanceRow {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String employeeId;
    private String officeId;
    private String date;
    private String shiftStart;
    private Long clockInAt;
    private Long clockOutAt;
    private String source;
    private String status;
    private String reason;
    private String correctedByName;
    @org.springframework.data.annotation.Transient private String employeeName;
    @org.springframework.data.annotation.Transient private String role;
    @org.springframework.data.annotation.Transient private AttendanceReport.View reported;
}
