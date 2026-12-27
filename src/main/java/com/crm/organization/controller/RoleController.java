package com.crm.organization.controller;

import com.crm.organization.dto.RoleRequests.CreateInput;
import com.crm.organization.dto.RoleRequests.GrantInput;
import com.crm.organization.dto.RoleRequests.PatchInput;
import com.crm.organization.dto.RoleRequests.RoleInput;
import com.crm.organization.model.RoleModels.BusinessOption;
import com.crm.organization.model.RoleModels.Grant;
import com.crm.organization.model.RoleModels.Permission;
import com.crm.organization.model.RoleModels.Role;
import com.crm.organization.model.RoleModels.SuggestedCode;
import com.crm.organization.service.RoleService;
import com.crm.organization.vo.RoleDetail;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/org")
class RoleController {
    private final RoleService roles;

    RoleController(RoleService roles) {
        this.roles = roles;
    }

    // 查询角色列表。
    @GetMapping("/roles")
    List<Role> roleList(Principal actor, @RequestParam(required = false) String roleType,
                        @RequestParam(required = false) String keyword) {
        return roles.list(actor.getName(), roleType, keyword);
    }

    @GetMapping("/roles/suggested-code")
    ResponseEntity<SuggestedCode> suggestedCode(Principal actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(roles.suggestCode(actor.getName()));
    }

    @GetMapping("/roles/business-options")
    List<BusinessOption> businessOptions(Principal actor) {
        return roles.businessOptions(actor.getName());
    }

    // 查询指定角色的详情及已分配的权限点。
    @GetMapping("/roles/{id}")
    RoleDetail role(Principal actor, @PathVariable @Positive long id) {
        return roles.get(actor.getName(), id);
    }

    // 新建或复制角色，兼容旧客户端创建时显式分配权限点。
    @PostMapping("/roles")
    ResponseEntity<RoleDetail> addRole(Principal actor, @Valid @RequestBody CreateInput input) {
        RoleDetail created = roles.create(actor.getName(), input);
        return ResponseEntity.created(URI.create("/api/org/roles/" + created.role().id())).body(created);
    }

    @PatchMapping("/roles/{id}")
    RoleDetail patchRole(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody PatchInput input) {
        return roles.patch(actor.getName(), id, input);
    }

    @DeleteMapping("/roles/{id}")
    ResponseEntity<Void> deleteRole(Principal actor, @PathVariable @Positive long id) {
        roles.delete(actor.getName(), id);
        return ResponseEntity.noContent().build();
    }

    // 更新自定义角色的资料、启用状态和权限点。
    @PutMapping("/roles/{id}")
    RoleDetail updateRole(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody RoleInput input) {
        return roles.update(actor.getName(), id, input);
    }

    // 查询用于配置角色的权限点列表。
    @GetMapping("/permissions")
    List<Permission> permissions(Principal actor) {
        return roles.permissions(actor.getName());
    }

    // 查询指定员工已获配的角色及各自的生效范围。
    @GetMapping("/employees/{id}/roles")
    List<Grant> employeeRoles(Principal actor, @PathVariable @Positive long id) {
        return roles.grants(actor.getName(), id);
    }

    // 给指定员工分配角色并设置生效范围。
    @PostMapping("/employees/{id}/roles")
    ResponseEntity<Grant> grant(Principal actor, @PathVariable @Positive long id,
                               @Valid @RequestBody GrantInput input) {
        return ResponseEntity.status(201).body(roles.grant(actor.getName(), id, input));
    }

    // 撤销指定员工的一条角色分配记录。
    @DeleteMapping("/employees/{id}/roles/{grantId}")
    ResponseEntity<Void> revoke(Principal actor, @PathVariable @Positive long id, @PathVariable @Positive long grantId) {
        roles.revoke(actor.getName(), id, grantId);
        return ResponseEntity.noContent().build();
    }
}
