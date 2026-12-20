package com.crm.organization.controller;

import com.crm.organization.dto.EmployeeRequests.Activation;
import com.crm.organization.service.ActivationService;
import com.crm.organization.service.EmployeeFinance;
import com.crm.organization.service.EmployeePermissions;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

import java.security.Principal;

@RestController
class EmployeeIdentityController {
    private final EmployeePermissions permissions;
    private final ActivationService activation;
    private final EmployeeFinance finance;

    EmployeeIdentityController(EmployeePermissions permissions, ActivationService activation, EmployeeFinance finance) {
        this.permissions = permissions;
        this.activation = activation;
        this.finance = finance;
    }

    @GetMapping("/api/auth/me")
    EmployeePermissions.Me me(Principal actor) {
        return permissions.me(actor.getName());
    }

    @PostMapping("/api/auth/activate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void activate(@Valid @RequestBody Activation input) {
        activation.activate(input);
    }

    @GetMapping("/api/org/employees/{id}/effective-permissions")
    EmployeePermissions.Effective permissions(Principal actor, @PathVariable @Positive long id) {
        return permissions.effective(actor.getName(), id);
    }

    @GetMapping("/api/org/employees/{id}/finance")
    EmployeeFinance.Finance finance(Principal actor, @PathVariable @Positive long id) {
        return finance.get(actor.getName(), id);
    }

    @PutMapping("/api/org/employees/{id}/bank-account")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void bankAccount(Principal actor, @PathVariable @Positive long id, @RequestBody JsonNode input) {
        finance.save(actor.getName(), id, input);
    }
}
