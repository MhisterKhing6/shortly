package shortly.mandmcorp.dev.shortly.model.cc;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import shortly.mandmcorp.dev.shortly.model.cc.CcEnums.ArticleKind;

/** Knowledge base: script, answer or policy. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "cc_articles")
public class CcArticle {
    @Id
    private String id;
    @JsonIgnore
    private String companyId;
    private ArticleKind kind;
    private String title;
    private String body;
    private List<String> tags;
    /** Scripts only: the kinds of work they show on. */
    private List<String> forKinds;
    private Long updatedAt;
    private String updatedByName;
}
