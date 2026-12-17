package shortly.mandmcorp.dev.shortly.dto.request;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import shortly.mandmcorp.dev.shortly.enums.DepartmentRole;
import shortly.mandmcorp.dev.shortly.enums.UserRole;

@Data
public class UserRegistrationRequest {
    @NotBlank
    private String name;

    @NotBlank
    private String email;

    private String password;

    @NotBlank
    private String phoneNumber;

    @NotNull(message = "User role is required")
    private UserRole role;

    @NotNull(message = "Department role is required")
    private DepartmentRole departmentRole;

    private List<String> officeIds;

    /** Modules to give the user (AppModule names). Omitted = ["PARCEL"] (["STORAGE"] for the STORAGE role). */
    private List<String> modules;

    /** Single office (newer clients). Used when officeIds is empty. */
    private String officeId;

    public List<String> getOfficeIds() {
        if ((officeIds == null || officeIds.isEmpty()) && officeId != null && !officeId.isBlank()) {
            return new java.util.ArrayList<>(List.of(officeId.trim()));
        }
        return officeIds;
    }
}
