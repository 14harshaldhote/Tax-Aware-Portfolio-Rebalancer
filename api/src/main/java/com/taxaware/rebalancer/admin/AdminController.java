package com.taxaware.rebalancer.admin;

import com.taxaware.rebalancer.admin.AdminService.AdminUser;
import com.taxaware.rebalancer.admin.AdminService.RoleInfo;
import com.taxaware.rebalancer.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin", description = "Users, roles and what each role may do (admin only)")
public class AdminController {

    public record RolesRequest(@NotNull Set<Role> roles) {
    }

    public record ActiveRequest(@NotNull Boolean active) {
    }

    private final AdminService service;

    public AdminController(AdminService service) {
        this.service = service;
    }

    @GetMapping("/users")
    @Operation(summary = "Every user with roles, status, last sign-in and portfolios owned")
    public List<AdminUser> users() {
        return service.users();
    }

    @GetMapping("/roles")
    @Operation(summary = "Each role's permissions and how many active users hold it")
    public List<RoleInfo> roles() {
        return service.roles();
    }

    @PutMapping("/users/{id}/roles")
    @Operation(summary = "Replace a user's roles; they apply at the user's next sign-in or token refresh")
    public AdminUser setRoles(@PathVariable long id, @Valid @RequestBody RolesRequest request) {
        return service.setRoles(id, request.roles());
    }

    @PutMapping("/users/{id}/active")
    @Operation(summary = "Switch a user's sign-in on or off; switching off ends their sessions")
    public AdminUser setActive(@PathVariable long id, @Valid @RequestBody ActiveRequest request) {
        return service.setActive(id, request.active());
    }
}
