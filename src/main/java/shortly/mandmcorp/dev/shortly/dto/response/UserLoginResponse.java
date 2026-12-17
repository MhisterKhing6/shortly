package shortly.mandmcorp.dev.shortly.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;
import lombok.Data;
import shortly.mandmcorp.dev.shortly.enums.DepartmentRole;
import shortly.mandmcorp.dev.shortly.model.Office;

@Data
@Builder
public class UserLoginResponse {
    private String userId;
    private String token;
    private String phoneNumber;
    private String name;
    private String role;
    private DepartmentRole departmentRole;
    private String companyId;
    private String companyName;
    private Office office;

    /** The company's modules. Left out for companies without a products list, so the frontend keeps today's behaviour. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private java.util.List<String> products;

    /** The modules this person can open (only ones the company has). Left out with products. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private java.util.List<String> modules;

}
