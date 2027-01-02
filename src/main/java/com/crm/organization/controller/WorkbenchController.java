package com.crm.organization.controller;

import com.crm.organization.service.WorkbenchButtons;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
class WorkbenchController {
    private final WorkbenchButtons buttons;

    WorkbenchController(WorkbenchButtons buttons) { this.buttons=buttons; }

    @GetMapping("/api/org/workbench/objects/{code}/buttons")
    ResponseEntity<WorkbenchButtons.Result> get(Principal actor,@PathVariable String code) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(buttons.get(actor.getName(),code));
    }
}
