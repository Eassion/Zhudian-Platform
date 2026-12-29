package com.crm.organization.controller;

import com.crm.common.web.Page;
import com.crm.organization.dto.PermissionGroups.*;
import com.crm.organization.service.PermissionGroupService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/org/permission-groups")
class PermissionGroupController {
    private final PermissionGroupService groups;

    PermissionGroupController(PermissionGroupService groups) {
        this.groups = groups;
    }

    @GetMapping
    Page<Summary> list(Principal actor, @RequestParam(defaultValue = "") @Size(max=128) String keyword,
                       @RequestParam(required = false) Boolean enabled,
                       @RequestParam(defaultValue = "0") @Min(0) int page,
                       @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return groups.list(actor.getName(), keyword, enabled, page, size);
    }

    @GetMapping("/objects")
    List<Target> objects(Principal actor) {
        return groups.objects(actor.getName());
    }

    @GetMapping("/suggested-code")
    Map<String,String> suggestedCode(Principal actor) {
        return Map.of("code", groups.suggestedCode(actor.getName()));
    }

    @GetMapping("/{id}/object-permissions")
    ResponseEntity<Permissions> permissions(Principal actor, @PathVariable @Positive long id) {
        return response(groups.permissions(actor.getName(), id));
    }

    @PutMapping("/{id}/object-permissions")
    ResponseEntity<Permissions> replace(Principal actor, @PathVariable @Positive long id,
                                        @RequestHeader(value="If-Match", required=false) String tag,
                                        @Valid @RequestBody Config input) {
        return response(groups.replace(actor.getName(), id, tag, input));
    }

    private ResponseEntity<Permissions> response(Permissions data) {
        return ResponseEntity.ok().eTag(groups.etag(data.id(), data.version())).body(data);
    }

    @GetMapping("/object-permissions/matrix")
    Page<MatrixRow> matrix(Principal actor, @RequestParam @NotBlank String objectCode,
                           @RequestParam @NotBlank String actionCode,
                           @RequestParam(defaultValue="0") @Min(0) int page,
                           @RequestParam(defaultValue="20") @Min(1) @Max(100) int size) {
        return groups.matrix(actor.getName(), objectCode, actionCode, page, size);
    }

    @PostMapping("/object-permissions/batch")
    ResponseEntity<Void> batch(Principal actor, @Valid @RequestBody Batch input) {
        groups.batch(actor.getName(), input);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}")
    ResponseEntity<Detail> detail(Principal actor, @PathVariable @Positive long id) {
        return response(groups.get(actor.getName(), id), false);
    }

    @PostMapping
    ResponseEntity<Detail> create(Principal actor, @Valid @RequestBody Input input) {
        return response(groups.save(actor.getName(), null, null, input), true);
    }

    @PutMapping("/{id}")
    ResponseEntity<Detail> update(Principal actor, @PathVariable @Positive long id,
                                  @RequestHeader(value="If-Match", required=false) String tag,
                                  @Valid @RequestBody Input input) {
        return response(groups.save(actor.getName(), id, tag, input), false);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(Principal actor, @PathVariable @Positive long id,
                                @RequestHeader(value="If-Match", required=false) String tag) {
        groups.delete(actor.getName(), id, tag);
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Detail> response(Detail detail, boolean created) {
        var builder = created ? ResponseEntity.created(URI.create("/api/org/permission-groups/" + detail.id()))
                              : ResponseEntity.ok();
        return builder.eTag(groups.etag(detail.id(), detail.version())).body(detail);
    }
}
