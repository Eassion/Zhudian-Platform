package com.crm.organization.controller;

import com.crm.organization.dto.ObjectCatalog.*;
import com.crm.organization.service.ObjectCatalogService;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/org/objects")
class ObjectCatalogController {
    private final ObjectCatalogService catalog;

    ObjectCatalogController(ObjectCatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping
    List<Node> list(Principal actor, @RequestParam(defaultValue = "") @Size(max = 128) String keyword,
                    @RequestParam(defaultValue = "name") SortBy sortBy,
                    @RequestParam(defaultValue = "ASC") Direction sortOrder) {
        return catalog.list(actor.getName(), keyword.strip(), sortBy, sortOrder);
    }

    @GetMapping("/{code}")
    Info detail(Principal actor, @PathVariable String code) {
        return catalog.detail(actor.getName(), code);
    }

    @GetMapping("/{code}/fields")
    List<Field> fields(Principal actor, @PathVariable String code) {
        return catalog.fields(actor.getName(), code);
    }

    @GetMapping("/{code}/business-types")
    List<BusinessType> businessTypes(Principal actor, @PathVariable String code) {
        return catalog.businessTypes(actor.getName(), code);
    }

    @GetMapping("/{code}/relations")
    Relations relations(Principal actor, @PathVariable String code) {
        return catalog.relations(actor.getName(), code);
    }
}
