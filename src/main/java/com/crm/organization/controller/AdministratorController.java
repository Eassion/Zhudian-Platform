package com.crm.organization.controller;

import com.crm.organization.service.AdministratorService;
import com.crm.organization.service.AdministratorService.Roster;
import com.crm.organization.service.PermissionGroupService;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Set;

@RestController
@RequestMapping("/api/org")
class AdministratorController {
    private final AdministratorService service;
    private final PermissionGroupService groups;

    AdministratorController(AdministratorService service, PermissionGroupService groups) {
        this.service=service;
        this.groups=groups;
    }

    record Members(@NotNull Set<@NotNull @Positive Long> employeeIds) {
        @JsonAnySetter
        public void reject(String key,Object value) { throw new IllegalArgumentException("仅支持直接员工"); }
    }
    record Password(@NotBlank String currentPassword,@NotBlank String newPassword) {}

    @GetMapping("/permission-groups/{id}/administrators")
    ResponseEntity<Roster> get(Principal actor,@PathVariable long id) {
        return response(service.get(actor.getName(),id));
    }

    @PutMapping("/permission-groups/{id}/administrators")
    ResponseEntity<Roster> replace(Principal actor,@PathVariable long id,
            @RequestHeader(value="If-Match",required=false) String tag,@Valid @RequestBody Members body) {
        return response(service.replace(actor.getName(),id,tag,body.employeeIds()));
    }

    @PutMapping("/administrators/me/password")
    ResponseEntity<Void> password(Principal actor,@Valid @RequestBody Password body) {
        service.changePassword(actor.getName(),body.currentPassword(),body.newPassword());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Roster> response(Roster data) {
        return ResponseEntity.ok().eTag(groups.etag(data.id(),data.version())).body(data);
    }
}
