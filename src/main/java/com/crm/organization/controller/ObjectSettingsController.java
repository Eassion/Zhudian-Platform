package com.crm.organization.controller;

import com.crm.organization.dto.PermissionGroups.Button;
import com.crm.organization.service.ObjectSettingsService;
import com.crm.organization.service.ObjectSettingsService.Patch;
import com.crm.organization.service.ObjectSettingsService.Settings;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/org/objects/{code}")
class ObjectSettingsController {
    private final ObjectSettingsService service;

    ObjectSettingsController(ObjectSettingsService service) {
        this.service = service;
    }

    @GetMapping("/buttons")
    List<Button> buttons(Principal actor, @PathVariable String code) {
        return service.buttons(actor.getName(),code);
    }

    @GetMapping({"/settings","/buttons/{api}/permissions"})
    ResponseEntity<Settings> get(Principal actor, @PathVariable String code,
                                 @PathVariable(required=false) String api) {
        return response(service.get(actor.getName(),code,api));
    }

    @PatchMapping({"/settings","/buttons/{api}/permissions"})
    ResponseEntity<Settings> patch(Principal actor, @PathVariable String code,
                                   @PathVariable(required=false) String api,
                                   @RequestHeader(value="If-Match",required=false) String tag,
                                   @Valid @RequestBody Patch input) {
        return response(service.patch(actor.getName(),code,api,tag,input));
    }

    private ResponseEntity<Settings> response(Settings data) {
        return ResponseEntity.ok().eTag(data.etag()).body(data);
    }
}
