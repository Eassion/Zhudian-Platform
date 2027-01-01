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
    private final ObjectActionCatalog directory;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;

    PermissionGroupService(PermissionGroupRepository groups, OrganizationAccess access, OrganizationWrites writes, ObjectActionCatalog directory) {
        this.directory = directory;
        this.groups = groups;
        this.access = access;
        this.writes = writes;
    }

    long authorize(String login) {
        long actor = access.employeeId(login);
        access.requireAdministrator(actor);
        return actor;
    }

    @Transactional(readOnly = true)
    public Page<Summary> list(String login, String keyword, Boolean enabled, int page, int size) {
        authorize(login);
        var result = groups.list(keyword.strip(), enabled, page, size);
        return new Page<>(result.items().stream().map(g -> g.isManaged()
                ? new Summary(g.id(),g.code(),g.name(),true,groups.administrators().size(),
                    directory.load().targets().size(),g.systemKey()) : g).toList(),result.total(),page,size);
    }

    @Transactional(readOnly = true)
    public ObjectActionCatalog.Snapshot objects(String login) {
        authorize(login);
        return directory.load();
    }

    public String suggestedCode(String login) {
        authorize(login);
        return groups.suggestedCode();
    }

    public record Versioned<T>(T value, String revision) {}

    @Transactional(readOnly = true)
    public Versioned<Detail> get(String login, long id) {
        var snapshot = objects(login);
        return new Versioned<>(detail(id,snapshot),snapshot.version());
    }

    private Detail detail(long id, ObjectActionCatalog.Snapshot snapshot) {
        var detail = groups.get(id, false);
        if (!detail.isManaged()) return detail;
        var members = new Members(groups.administrators(),Set.of(),Set.of());
        var targets = snapshot.targets();
        var actions = targets.values().stream().flatMap(t -> t.actions().stream()
                .map(a -> new Action(t.code(),a,a.equals("VIEW") ? Scope.COMPANY : null,Set.of()))).toList();
        return new Detail(id,detail.code(),detail.name(),detail.description(),true,detail.createdBy(),detail.createdAt(),
                detail.updatedBy(),detail.updatedAt(),detail.version(),members,targets.keySet(),actions,
                groups.references(members,actions),detail.systemKey());
    }

    public String etag(long id, long version) {
        return "\"group-" + id + "-" + version + "\"";
    }

    private Detail lock(long id, String tag) {
        if (tag == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "缺少 If-Match");
        Detail old = groups.get(id, true);
        if (!etag(id, old.version()).equals(tag))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "权限组已变化，请刷新后重试");
        if (old.isManaged()) throw ApiErrors.conflict("超级管理员组由系统维护");
        return old;
    }

    public void delete(String login, long id, String tag) {
        writes.runIdentityChange(() -> {
            authorize(login);
            if (lock(id, tag).systemKey()!=null) throw ApiErrors.conflict("预置组不能删除");
            groups.delete(id);
            return null;
        });
    }

    public Detail save(String login, Long id, String tag, String revision, Input input) {
        return writes.runIdentityChange(() -> {
            long actor = authorize(login);
            Detail old = id == null ? null : lock(id, tag);
            if (old != null && old.systemKey()!=null && !old.name().equals(input.name.strip()))
                throw ApiErrors.conflict("预置组不能改名");
            if (old != null && input.code != null && !input.code.equals(old.code()))
                throw ApiErrors.badRequest("权限组编码不可修改");
            if (old == null && input.code == null) input.code = groups.suggestedCode();
            if (input.copyFromGroupId != null) {
                if (old != null || input.actions != null || input.objectCodes != null)
                    throw ApiErrors.badRequest("仅新建时可复制，不能同时提交对象授权");
                var source = lock(input.copyFromGroupId, tag);
                if (Boolean.TRUE.equals(input.enabled) || input.members != null)
                    throw ApiErrors.badRequest("副本须停用且不能指定成员");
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
                if (input.objectCodes == null) throw ApiErrors.badRequest("请同时提交已选对象");
                config = new Config(input.objectCodes, input.actions);
                var catalog = directory.load();
                catalog.check(revision);
                validate(config, previous, catalog);
            }
            if (old != null && old.name().equals(input.name.strip()) && Objects.equals(old.description(),input.description)
                    && old.enabled()==input.enabled && old.members().equals(input.members)
                    && (config==null || same(previous,config))) return old;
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

    private boolean same(Config a, Config b) {
        return a.objectCodes().equals(b.objectCodes()) && new HashSet<>(a.actions()).equals(new HashSet<>(b.actions()));
    }

    private void validate(Config config, Config old, ObjectActionCatalog.Snapshot catalog) {
        if (!catalog.targets().keySet().containsAll(config.objectCodes())) throw ApiErrors.badRequest("仅支持顶层对象");
        var selected = new HashMap<String,Set<String>>();
        var retained = old == null ? Set.<Action>of() : new HashSet<>(old.actions());
        for (var a : config.actions()) {
            if (!config.objectCodes().contains(a.objectCode())) throw ApiErrors.badRequest("请先选择操作所属对象");
            if (!selected.computeIfAbsent(a.objectCode(), k -> new HashSet<>()).add(a.actionCode()))
                throw ApiErrors.badRequest("同一对象不能重复配置相同操作");
            Permission p = catalog.permission(a.objectCode(), a.actionCode());
            if (retained.contains(a)) continue;
            if (!p.enabled()) throw ApiErrors.badRequest("操作未开放");
            if (!a.departmentIds().isEmpty() || a.scopeType() != null && !p.scopeOptions().contains(a.scopeType()))
                throw ApiErrors.badRequest("操作范围无效，历史指定部门仅可保留或撤销");
            if (p.scopeKind() == ScopeKind.VIEW && a.scopeType() == null)
                throw ApiErrors.badRequest("查看必须设置范围");
        }
        for (var a : config.actions()) {
            if (catalog.permission(a.objectCode(),a.actionCode()).requiresView()
                    && !selected.get(a.objectCode()).contains("VIEW"))
                throw ApiErrors.badRequest("操作已有记录必须同时授予查看权限");
        }
    }

    @Transactional(readOnly = true)
    public Versioned<Permissions> permissions(String login, long id) {
        var snapshot = objects(login);
        return new Versioned<>(states(detail(id,snapshot),snapshot),snapshot.version());
    }

    private Permissions states(Detail group, ObjectActionCatalog.Snapshot catalog) {
        var selected = new HashMap<String,Set<String>>();
        for (Action a : group.actions())
            selected.computeIfAbsent(a.objectCode(), k -> new HashSet<>()).add(a.actionCode());
        var states = new ArrayList<State>();
        for (var code : group.objectCodes()) {
            var checked = selected.getOrDefault(code, Set.of());
            for (var p : catalog.targets().get(code).permissions()) {
                String reason = group.isManaged() ? "系统托管" : !p.enabled() ? p.reason()
                        : p.requiresView() && !checked.contains("VIEW") ? "需先授权查看" : null;
                states.add(new State(code,p.actionCode(),checked.contains(p.actionCode()),reason!=null,reason));
            }
        }
        return new Permissions(group.id(), group.version(), group.objectCodes(), group.actions(), states, group.isManaged());
    }

    public Permissions replace(String login, long id, String tag, String revision, Config config) {
        return writes.runIdentityChange(() -> {
            long actor = authorize(login);
            var old = lock(id, tag);
            var catalog = directory.load();
            catalog.check(revision);
            validate(config, old.config(), catalog);
            if (!same(old.config(),config)) groups.updatePermissions(id, old.config(), config, actor);
            return states(groups.get(id, false), catalog);
        });
    }

    @Transactional(readOnly = true)
    public Versioned<Page<MatrixRow>> matrix(String login, String object, String action, int page, int size) {
        var snapshot = objects(login);
        return new Versioned<>(new Page<>(rows(snapshot,object,action,(long)page*size,size),
                groups.count(),page,size),snapshot.version());
    }

    List<MatrixRow> rows(ObjectActionCatalog.Snapshot catalog, String object, String op, long offset, int size) {
        Permission permission = catalog.permission(object,op);
        var headers = groups.headers(offset,size);
        if (headers.isEmpty()) return List.of();
        var ids = new HashSet<Long>();
        headers.forEach(h -> ids.add(h.id()));
        var configs = groups.configs(ids,object);
        var result = new ArrayList<MatrixRow>();
        for (var h : headers) {
            var actions = configs.get(h.id()).actions();
            Action view = null, current = null;
            var dependents = new ArrayList<String>();
            for (var a : actions) {
                if (a.actionCode().equals("VIEW")) view = a;
                if (a.actionCode().equals(op)) current = a;
                if (catalog.permission(object,a.actionCode()).requiresView()) dependents.add(a.actionCode());
            }
            Scope viewScope = h.managed() ? (catalog.permission(object,"VIEW").enabled() ? Scope.COMPANY : null)
                    : view == null ? null : view.scopeType();
            boolean checked = h.managed() ? permission.enabled() : current != null;
            String reason = h.managed() ? "系统托管" : !permission.enabled() ? permission.reason()
                    : permission.requiresView() && viewScope == null ? "需先授权查看" : null;
            Scope scope = current == null ? null : current.scopeType();
            result.add(new MatrixRow(h.id(),h.name(),h.enabled(),h.version(),checked,reason!=null,
                    op.equals("VIEW") ? viewScope : scope,viewScope,op.equals("VIEW") ? null : scope,
                    current==null ? Set.of() : current.departmentIds(),h.managed(),reason,dependents));
        }
        return result;
    }

    public void batch(String login, String revision, Batch input) {
        writes.runIdentityChange(() -> {
            long actor = authorize(login);
            var catalog = directory.load();
            catalog.check(revision);
            if (input.scopeType()!=null && (input.operation()!=Operation.GRANT || !input.actionCodes().contains("VIEW")))
                throw ApiErrors.badRequest("仅授权查看时可指定查看范围");
            var changes = input.groups().stream().map(g -> new Change(g.id(),g.version(),
                    input.operation()==Operation.GRANT,input.scopeType())).toList();
            change(actor,catalog,input.objectCode(),input.actionCodes(),changes,false);
            return null;
        });
    }

    // 普通批量操作可预配置停用组。对象和按钮侧只改启用组，不覆盖已有独立范围。
    boolean change(long actor, ObjectActionCatalog.Snapshot catalog, String object, Set<String> ops,
                   List<Change> changes, boolean fromObject) {
        for (String op : ops) {
            var p = catalog.permission(object,op);
            if (!p.enabled() || ((!fromObject || changes.size()>1) && !p.supportBatch()))
                throw ApiErrors.badRequest("该操作未开放或不支持批量设置");
        }
        if (changes.isEmpty()) return false;
        var byId = new TreeMap<Long,Change>();
        for (var change : changes) {
            if (byId.put(change.id(),change)!=null) throw ApiErrors.badRequest("权限组重复");
            if (change.scopeType()!=null && (!SCOPES.contains(change.scopeType()) || !change.allowed()
                    || !ops.contains("VIEW"))) throw ApiErrors.badRequest("查看范围无效");
        }
        var locked = groups.lockHeaders(byId.keySet());
        if (locked.size()!=changes.size()) throw ApiErrors.notFound("权限组不存在");
        var configs = groups.configs(byId.keySet(),object);
        var updates = new LinkedHashMap<Long,Config>();
        for (var h : locked) {
            var change = byId.get(h.id());
            if (change.version()!=h.version())
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"权限组已变化");
            if (h.managed() || fromObject && !h.enabled()) throw ApiErrors.conflict("不可修改该组");
            Config old = configs.get(h.id());
            var actions = new ArrayList<>(old.actions());
            var codes = new HashSet<>(old.objectCodes());
            if (change.allowed()) {
                codes.add(object);
                for (var op : ops) {
                    if (actions.stream().noneMatch(a -> a.actionCode().equals(op))) {
                        actions.add(new Action(object,op,op.equals("VIEW") ? change.scopeType() : null,Set.of()));
                    } else if (fromObject && change.scopeType()!=null) {
                        throw ApiErrors.badRequest("请在组页调整已有范围");
                    }
                }
            } else {
                actions.removeIf(a -> ops.contains(a.actionCode()) || ops.contains("VIEW")
                        && catalog.permission(object,a.actionCode()).requiresView());
            }
            var next = new Config(codes,actions);
            if (same(old,next)) continue;
            validate(next,old,catalog);
            updates.put(h.id(),next);
        }
        updates.forEach((id,next) -> groups.updatePermissions(id,configs.get(id),next,actor));
        return !updates.isEmpty();
    }
}
