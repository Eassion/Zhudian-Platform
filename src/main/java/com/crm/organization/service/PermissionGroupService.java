package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.common.web.Page;
import com.crm.organization.dto.PermissionGroups.*;
import com.crm.organization.repository.PermissionGroupRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class PermissionGroupService {
    private final PermissionGroupRepository groups;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;
    private final JsonMapper json;

    PermissionGroupService(PermissionGroupRepository groups, OrganizationAccess access,
                           OrganizationWrites writes, JsonMapper json) {
        this.groups = groups;
        this.access = access;
        this.writes = writes;
        this.json = json;
    }

    private void authorize(String login) {
        access.requireAdministrator(access.employeeId(login));
    }

    @Transactional(readOnly = true)
    public Page<Summary> list(String login, String keyword, Boolean enabled, int page, int size) {
        authorize(login);
        return groups.list(keyword.strip(), enabled, page, size);
    }

    public List<Target> objects(String login) {
        authorize(login);
        return groups.objects(ObjectAccessService.ACTIONS);
    }

    @Transactional(readOnly = true)
    public Detail get(String login, long id) {
        authorize(login);
        return groups.get(id, false);
    }

    public String etag(Detail detail) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(detail));
            return "\"" + HexFormat.of().formatHex(digest) + "\"";
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Detail lock(long id, String tag) {
        if (tag == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "缺少 If-Match");
        Detail old = groups.get(id, true);
        if (!etag(old).equals(tag))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "权限组已变化，请刷新后重试");
        return old;
    }

    public void delete(String login, long id, String tag) {
        writes.runIdentityChange(() -> {
            authorize(login);
            lock(id, tag);
            groups.delete(id);
            return null;
        });
    }

    public Detail save(String login, Long id, String tag, Input input) {
        return writes.runIdentityChange(() -> {
            authorize(login);
            Detail old = id == null ? null : lock(id, tag);
            validate(input, old);
            return groups.get(groups.save(old, input), false);
        });
    }

    private void validate(Input input, Detail old) {
        var supported = new HashMap<String,List<String>>();
        groups.objects(ObjectAccessService.ACTIONS).forEach(t -> supported.put(t.code(), t.actions()));
        var selected = new HashMap<String,Set<String>>();
        for (var a : input.actions()) {
            if (!supported.getOrDefault(a.objectCode(), List.of()).contains(a.actionCode()))
                throw ApiErrors.badRequest("对象或操作未开放");
            if (!selected.computeIfAbsent(a.objectCode(), k -> new HashSet<>()).add(a.actionCode()))
                throw ApiErrors.badRequest("同一对象不能重复配置相同操作");
            boolean custom = a.scopeType() == Scope.CUSTOM || a.scopeType() == Scope.CUSTOM_TREE;
            if (custom == a.departmentIds().isEmpty()) throw ApiErrors.badRequest("数据范围与指定部门不匹配");
        }
        for (var actions : selected.values()) {
            if (!actions.contains("VIEW") && actions.stream().anyMatch(a -> !a.equals("CREATE")))
                throw ApiErrors.badRequest("操作已有记录必须同时授予查看权限");
        }

        for (Ref ref : groups.references(input.members(), input.actions())) {
            if (ref.active()) continue;
            boolean retained = old != null && switch (ref.type()) {
                case "EMPLOYEE" -> old.members().employeeIds().contains(ref.id());
                case "ROLE" -> old.members().roleIds().contains(ref.id());
                default -> old.members().departmentIds().contains(ref.id())
                        && input.actions().stream().noneMatch(a -> a.departmentIds().contains(ref.id()));
            };
            if (!retained) throw ApiErrors.conflict("成员或指定部门不可用：" + ref.name());
        }
    }
}
