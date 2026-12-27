package com.crm.organization.controller;

import com.crm.organization.service.PageWatermarkSettings;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@RequestMapping("/api/org/page-watermark/config")
class PageWatermarkSettingsController {
    private final PageWatermarkSettings settings;

    PageWatermarkSettingsController(PageWatermarkSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    ResponseEntity<PageWatermarkSettings.Config> get(Principal actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.get(actor.getName()));
    }

    @PutMapping
    PageWatermarkSettings.Config update(Principal actor, @Valid @RequestBody PageWatermarkSettings.Config input) {
        return settings.update(actor.getName(), input);
    }
}
