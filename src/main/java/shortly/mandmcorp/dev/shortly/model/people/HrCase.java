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
@Document(collection = "people_cases")
public class HrCase {
    @Id private String id;
    @JsonIgnore private String companyId;

    private String ref;
    private String kind;
    private String employeeId;
    private String employeeName;
    private String officeId;
    private String status;
    private Long openedAt;
    private String openedByName;
    private String summary;
    private String standard;
    private String support;
    private List<Checkpoint> checkpoints;
    private String allegation;
    private String facts;
    private String interimAction;
    private String employeeResponse;
    private Long respondedAt;
    private String responseWaived;
    private String outcome;
    private String pipOutcome;
    private Integer extensions;
    private String category;
    private Boolean confidential;
    private String routedTo;
    private String decision;
    private Long decidedAt;
    private String decidedByName;
    private Long appealBy;
    private Long closedAt;
    @Builder.Default private List<Note> notes = new ArrayList<>();

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Checkpoint { @EpochDay @io.swagger.v3.oas.annotations.media.Schema(type = "integer", format = "int64", description = "Epoch ms, start of the day (Africa/Accra)") private String dueOn; private String target; private String result; private String note; }

    @Data @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Note { private Long at; private String byName; private String text; private String kind; private String url; }
}
