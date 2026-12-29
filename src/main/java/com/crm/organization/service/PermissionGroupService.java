package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.common.web.Page;
import com.crm.organization.dto.PermissionGroups.*;
import com.crm.organization.repository.PermissionGroupRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static com.crm.organization.dto.PermissionGroups.SCOPES;

@Service
public class PermissionGroupService {
    private final PermissionGroupRepository groups;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;

    PermissionGroupService(PermissionGroupRepository groups, OrganizationAccess access, OrganizationWrites writes) {
        this.groups = groups;
        this.access = access;
        this.writes = writes;
    }

    private long authorize(String login) {
        long actor = access.employeeId(login);
        access.requireAdministrator(actor);
        return actor;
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

    public String suggestedCode(String login) {
        authorize(login);
        return groups.suggestedCode();
    }

    @Transactional(readOnly = true)
    public Detail get(String login, long id) {
        authorize(login);
        return groups.get(id, false);
    }

    public String etag(long id, long version) {
        return "\"group-" + id + "-" + version + "\"";
    }

    private Detail lock(long id, String tag) {
        if (tag == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "缺少 If-Match");
        Detail old = groups.get(id, true);
        if (!etag(id, old.version()).equals(tag))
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
            long actor = authorize(login);
            Detail old = id == null ? null : lock(id, tag);
            if (old != null && input.code != null && !input.code.equals(old.code()))
                throw ApiErrors.badRequest("权限组编码不可修改");
            if (old == null && input.code == null) input.code = groups.suggestedCode();
            if (input.copyFromGroupId != null) {
                if (old != null || input.actions != null || input.objectCodes != null)
                    throw ApiErrors.badRequest("仅新建时可复制，不能同时提交对象授权");
                var source = groups.get(input.copyFromGroupId, true);
                input.objectCodes = source.objectCodes();
                input.actions = source.actions();
                if (input.description == null) input.description = source.description();
            }
            if (old != null && input.description == null) input.description = old.description();
            if (input.enabled == null) input.enabled = old != null && old.enabled();
            if (input.members == null) input.members = old == null
                    ? new Members(Set.of(), Set.of(), Set.of()) : old.members();
            validateMembers(input.members, old);
            Config previous = old == null ? null : old.config();
            Config config = null;
            if (input.actions != null || input.objectCodes != null) {
                if (input.actions == null) throw ApiErrors.badRequest("请同时提交操作列表");
                // 兼容 V4 只提交完整操作列表的请求。
                if (input.objectCodes == null) {
                    input.objectCodes = new HashSet<>();
                    for (Action a : input.actions) input.objectCodes.add(a.objectCode());
                }
                config = new Config(input.objectCodes, input.actions);
                validate(config, previous, catalog());
            }
            long saved = groups.save(old, input, actor);
            if (config != null) groups.syncPermissions(saved, previous, config);
            return groups.get(saved, false);
        });
    }

    private void validateMembers(Members members, Detail old) {
        for (Ref ref : groups.references(members, List.of())) {
            if (ref.active()) continue;
            boolean retained = old != null && switch (ref.type()) {
                case "EMPLOYEE" -> old.members().employeeIds().contains(ref.id());
                case "ROLE" -> old.members().roleIds().contains(ref.id());
                default -> old.members().departmentIds().contains(ref.id());
            };
            if (!retained) throw ApiErrors.conflict("成员不可用：" + ref.name());
        }
    }

    private Map<String,Target> catalog() {
        var catalog = new HashMap<String,Target>();
        groups.objects(ObjectAccessService.ACTIONS).forEach(t -> catalog.put(t.code(), t));
        return catalog;
    }

    private Permission permission(Map<String,Target> catalog, String object, String action) {
        Target target = catalog.get(object);
        if (target == null) throw ApiErrors.badRequest("对象未开放");
        return target.permissions().stream().filter(p -> p.actionCode().equals(action)).findFirst()
                .orElseThrow(() -> ApiErrors.badRequest("操作未开放"));
    }

    private void validate(Config config, Config old, Map<String,Target> catalog) {
        if (!catalog.keySet().containsAll(config.objectCodes())) throw ApiErrors.badRequest("仅支持顶层对象");
        var selected = new HashMap<String,Set<String>>();
        for (var a : config.actions()) {
            if (!config.objectCodes().contains(a.objectCode())) throw ApiErrors.badRequest("请先选择操作所属对象");
            if (!selected.computeIfAbsent(a.objectCode(), k -> new HashSet<>()).add(a.actionCode()))
                throw ApiErrors.badRequest("同一对象不能重复配置相同操作");
            Permission p = permission(catalog, a.objectCode(), a.actionCode());
            if (old != null && old.actions().contains(a)) continue;
            if (!p.enabled()) throw ApiErrors.badRequest("操作未开放");
            if (!a.departmentIds().isEmpty() || a.scopeType() != null && !p.scopeOptions().contains(a.scopeType()))
                throw ApiErrors.badRequest("操作范围无效，历史指定部门仅可保留或撤销");
            if (p.scopeKind() == ScopeKind.VIEW && a.scopeType() == null)
                throw ApiErrors.badRequest("查看必须设置范围");
        }
        for (var actions : selected.values()) {
            if (!actions.contains("VIEW") && actions.stream().anyMatch(a -> !a.equals("CREATE")))
                throw ApiErrors.badRequest("操作已有记录必须同时授予查看权限");
        }
    }

    @Transactional(readOnly = true)
    public Permissions permissions(String login, long id) {
        return states(get(login, id), catalog());
    }

    private Permissions states(Detail group, Map<String,Target> catalog) {
        var selected = new HashMap<String,Set<String>>();
        for (Action a : group.actions())
            selected.computeIfAbsent(a.objectCode(), k -> new HashSet<>()).add(a.actionCode());
        var states = new ArrayList<State>();
        for (var code : group.objectCodes()) {
            var checked = selected.getOrDefault(code, Set.of());
            for (var p : catalog.get(code).permissions()) {
                boolean locked = !p.enabled() || !checked.contains("VIEW")
                        && !Set.of("VIEW","CREATE").contains(p.actionCode());
                states.add(new State(code, p.actionCode(), checked.contains(p.actionCode()), locked));
            }
        }
        return new Permissions(group.id(), group.version(), group.objectCodes(), group.actions(), states);
    }

    public Permissions replace(String login, long id, String tag, Config config) {
        return writes.runIdentityChange(() -> {
            long actor = authorize(login);
            var old = lock(id, tag);
            var catalog = catalog();
            validate(config, old.config(), catalog);
            groups.updatePermissions(id, old.config(), config, actor);
            return states(groups.get(id, false), catalog);
        });
    }

    @Transactional(readOnly = true)
    public Page<MatrixRow> matrix(String login, String object, String action, int page, int size) {
        authorize(login);
        permission(catalog(), object, action);
        return groups.matrix(object, action, page, size);
    }

    public void batch(String login, Batch input) {
        writes.runIdentityChange(() -> {
            long actor = authorize(login);
            var catalog = catalog();
            for (var code : input.actionCodes()) {
                var p = permission(catalog, input.objectCode(), code);
                if (!p.enabled() || !p.supportBatch()) throw ApiErrors.badRequest("该操作不支持批量设置");
            }
            if (input.scopeType() != null && (!SCOPES.contains(input.scopeType())
                    || input.operation() != Operation.GRANT || !input.actionCodes().contains("VIEW")))
                throw ApiErrors.badRequest("仅授权查看时可指定查看范围");
            var ids = new TreeSet<Long>();
            for (var group : input.groups())
                if (!ids.add(group.id())) throw ApiErrors.badRequest("权限组重复");
            var versions = groups.lockVersions(ids);
            if (versions.size() != ids.size()) throw ApiErrors.notFound("权限组不存在");
            if (!new HashSet<>(versions).containsAll(input.groups()))
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "权限组已变化，请刷新后重试");
            var configs = groups.configs(ids, input.objectCode());
            for (long id : ids) {
                var old = configs.get(id);
                var actions = new ArrayList<>(old.actions());
                var codes = new HashSet<>(old.objectCodes());
                if (input.operation() == Operation.GRANT) {
                    codes.add(input.objectCode());
                    for (var op : input.actionCodes()) {
                        if (actions.stream().noneMatch(a -> a.actionCode().equals(op)))
                            actions.add(new Action(input.objectCode(), op, op.equals("VIEW") ? input.scopeType() : null, Set.of()));
                    }
                } else {
                    actions.removeIf(a -> input.actionCodes().contains(a.actionCode())
                            || input.actionCodes().contains("VIEW") && !a.actionCode().equals("CREATE"));
                }
                if (actions.equals(old.actions())) continue;
                var config = new Config(codes, actions);
                validate(config, old, catalog);
                groups.updatePermissions(id, old, config, actor);
            }
            return null;
        });
    }
}
