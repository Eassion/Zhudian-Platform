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

import static com.crm.organization.service.ObjectActionCatalog.HEADER;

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
    ResponseEntity<List<Target>> objects(Principal actor) {
        var snapshot = groups.objects(actor.getName());
        return ResponseEntity.ok().header(HEADER,snapshot.version()).body(List.copyOf(snapshot.targets().values()));
    }

    @GetMapping("/suggested-code")
    Map<String,String> suggestedCode(Principal actor) {
        return Map.of("code", groups.suggestedCode(actor.getName()));
    }

    @GetMapping("/{id}/object-permissions")
    ResponseEntity<Permissions> permissions(Principal actor, @PathVariable @Positive long id) {
        var data = groups.permissions(actor.getName(),id);
        return response(data.value(),data.revision());
    }

    @PutMapping("/{id}/object-permissions")
    ResponseEntity<Permissions> replace(Principal actor, @PathVariable @Positive long id,
                                        @RequestHeader(value="If-Match", required=false) String tag,
                                        @RequestHeader(value=HEADER,required=false) String revision,
                                        @Valid @RequestBody Config input) {
        return response(groups.replace(actor.getName(), id, tag, revision, input), revision);
    }

    private ResponseEntity<Permissions> response(Permissions data, String revision) {
        return ResponseEntity.ok().header(HEADER,revision).eTag(groups.etag(data.id(), data.version())).body(data);
    }

    @GetMapping("/object-permissions/matrix")
    ResponseEntity<Page<MatrixRow>> matrix(Principal actor, @RequestParam @NotBlank String objectCode,
                           @RequestParam @NotBlank String actionCode,
                           @RequestParam(defaultValue="0") @Min(0) int page,
                           @RequestParam(defaultValue="20") @Min(1) @Max(100) int size) {
        var data = groups.matrix(actor.getName(),objectCode,actionCode,page,size);
        return ResponseEntity.ok().header(HEADER,data.revision()).body(data.value());
    }

    @PostMapping("/object-permissions/batch")
    ResponseEntity<Void> batch(Principal actor, @RequestHeader(value=HEADER,required=false) String revision,
                               @Valid @RequestBody Batch input) {
        groups.batch(actor.getName(), revision, input);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}")
    ResponseEntity<Detail> detail(Principal actor, @PathVariable @Positive long id) {
        var data = groups.get(actor.getName(),id);
        return response(data.value(),false,data.revision());
    }

    @PostMapping
    ResponseEntity<Detail> create(Principal actor, @RequestHeader(value="If-Match",required=false) String tag,
                                  @RequestHeader(value=HEADER,required=false) String revision,
                                  @Valid @RequestBody Input input) {
        return response(groups.save(actor.getName(), null, tag, revision, input), true, input.actions == null ? null : revision);
    }

    @PutMapping("/{id}")
    ResponseEntity<Detail> update(Principal actor, @PathVariable @Positive long id,
                                  @RequestHeader(value="If-Match", required=false) String tag,
                                  @RequestHeader(value=HEADER,required=false) String revision,
                                  @Valid @RequestBody Input input) {
        return response(groups.save(actor.getName(), id, tag, revision, input), false, input.actions == null ? null : revision);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(Principal actor, @PathVariable @Positive long id,
                                @RequestHeader(value="If-Match", required=false) String tag) {
        groups.delete(actor.getName(), id, tag);
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Detail> response(Detail detail, boolean created, String revision) {
        var builder = created ? ResponseEntity.created(URI.create("/api/org/permission-groups/" + detail.id()))
                              : ResponseEntity.ok();
        if (revision != null) builder.header(HEADER,revision);
        return builder.eTag(groups.etag(detail.id(), detail.version())).body(detail);
    }
}
