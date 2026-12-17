package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.Channel;

/**
 * Message template. The API id is unique within a company ("tpl-missed" for system templates), so the
 * stored _id is companyId + ":" + id.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_templates")
public class CcTemplate {
    @Id
    @JsonIgnore
    private String docId;
    @JsonIgnore
    private String companyId;
    @Field("templateId")
    private String id;
    private String name;
    private Channel channel;
    private String body;
    private List<String> useFor;
    private boolean system;
    private Long updatedAt;
    private String updatedByName;
}
