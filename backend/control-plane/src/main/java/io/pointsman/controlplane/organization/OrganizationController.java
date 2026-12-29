package io.pointsman.controlplane.organization;

import io.pointsman.controlplane.organization.OrganizationService.MemberView;
import io.pointsman.controlplane.organization.OrganizationService.OrganizationView;
import io.pointsman.controlplane.security.CurrentUser;
import io.pointsman.controlplane.security.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class OrganizationController {

    record NameRequest(@NotBlank @Size(max = 120) String name) {
    }

    record AddMemberRequest(@NotBlank @Email String email, @NotNull Role role) {
    }

    record RoleRequest(@NotNull Role role) {
    }

    record EnabledRequest(@NotNull Boolean enabled) {
    }

    private final OrganizationService service;

    OrganizationController(OrganizationService service) {
        this.service = service;
    }

    @GetMapping("/organizations")
    List<OrganizationView> list(@AuthenticationPrincipal CurrentUser user) {
        return service.list(user);
    }

    @PostMapping("/organizations")
    @ResponseStatus(HttpStatus.CREATED)
    OrganizationView create(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody NameRequest request) {
        return service.create(user, request.name());
    }

    @PutMapping("/organization")
    OrganizationView rename(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody NameRequest request) {
        return service.rename(user, request.name());
    }

    @GetMapping("/organization/members")
    List<MemberView> members(@AuthenticationPrincipal CurrentUser user) {
        return service.members(user);
    }

    @PostMapping("/organization/members")
    @ResponseStatus(HttpStatus.CREATED)
    MemberView add(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody AddMemberRequest request) {
        return service.addMember(user, request.email(), request.role());
    }

    @PutMapping("/organization/members/{userId}")
    MemberView changeRole(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID userId, @Valid @RequestBody RoleRequest request) {
        return service.changeRole(user, userId, request.role());
    }

    @DeleteMapping("/organization/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID userId) {
        service.removeMember(user, userId);
    }

    @PutMapping("/users/{userId}/enabled")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setEnabled(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID userId, @Valid @RequestBody EnabledRequest request) {
        service.setEnabled(user, userId, request.enabled());
    }
}
