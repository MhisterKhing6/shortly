package shortly.mandmcorp.dev.shortly.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;
import shortly.mandmcorp.dev.shortly.enums.DepartmentRole;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.enums.UserStatusEnum;

@Data
@Builder
@Document(collection = "users")
public class User implements UserDetails {
    @Id
    private String userId;

    @NotBlank
    private String name;

    private String officeId;

    private String companyId;

    @NotBlank
    private String phoneNumber;
    
    @Indexed
    private String email;

    @Builder.Default
    private boolean availability = true;

    @NotBlank
    @JsonIgnore
    private String passwordHash;

    @NotNull
    private UserStatusEnum status;

    @Builder.Default
    private List<String> officeIds = new ArrayList<>();

    @NotNull
    private UserRole role;

    private DepartmentRole departmentRole;

    private String deviceImei;

    /**
     * Modules this person was given (AppModule names), set by the company admin. Null = not set yet:
     * the person gets their role's own module. Never stored for ADMIN, who gets every company product.
     */
    private List<String> modules;

    @CreatedDate
    private Long createdAt;

    @LastModifiedDate
    private Long updatedAt;

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return Collections.singletonList(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return phoneNumber;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true; 
    }

    @Override
    public boolean isAccountNonLocked() {
        return status != UserStatusEnum.ACTIVE; 
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return status == UserStatusEnum.ACTIVE;
    }
}
