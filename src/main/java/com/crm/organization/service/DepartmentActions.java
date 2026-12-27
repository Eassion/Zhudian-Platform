package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.DepartmentRequests.Operation;
import com.crm.organization.model.Department;
import com.crm.organization.model.DepartmentTree;
import com.crm.organization.repository.DepartmentRelations;
import com.crm.organization.repository.DepartmentRelations.Link;
import com.crm.organization.repository.DepartmentRelations.Member;
import com.crm.organization.repository.DepartmentRelations.Snapshot;
import com.crm.organization.repository.DepartmentRepository;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.vo.DepartmentImpact;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.crm.organization.dto.DepartmentRequests.Operation.*;
import static com.crm.organization.service.OrganizationAccess.*;

@Service
public class DepartmentActions {
    private final DepartmentRepository departments;
    private final DepartmentService service;
    private final DepartmentRelations relations;
    private final OrganizationAccess access;
    private final RoleRepository roles;
    private final OrganizationWrites writes;
    private final DepartmentConfirmation confirmations;

    public DepartmentActions(DepartmentRepository departments, DepartmentService service,
                             DepartmentRelations relations, OrganizationAccess access, RoleRepository roles,
                             OrganizationWrites writes, DepartmentConfirmation confirmations) {
        this.departments = departments;
        this.service = service;
        this.relations = relations;
        this.access = access;
        this.roles = roles;
        this.writes = writes;
        this.confirmations = confirmations;
    }

    // 确认前重新读取实际记录而非只对比数量，防止人数相同但人员已更换。
    private record State(long actor, Operation operation, Department source, Department target,
                         List<Department> subtree, List<Department> siblings,
                         Snapshot affected, Snapshot destination, String copyName) {}
    private record Plan(State state, int depth, List<String> conflicts) {}
    private record GrantKey(long employee, long role, String scope) {
        GrantKey(DepartmentRelations.Grant grant) {
            this(grant.employee(), grant.role(), grant.scope());
        }
    }

    @Transactional(readOnly = true)
    public DepartmentImpact preview(String login, long id, Operation operation, Long targetId) {
        Plan plan = plan(service.requireManagement(login), id, operation, targetId);
        State state = plan.state();
        var data = state.affected();
        var destination = state.destination().members().stream().map(Member::employee).collect(Collectors.toSet());
        int receivers = operation == DISABLE ? (int) data.members().stream()
                .filter(m -> m.primary() && m.active()).count() : 0;
        int duplicates = (int) data.members().stream()
                .filter(m -> operation == MERGE || m.primary() && m.active())
                .filter(m -> destination.contains(m.employee())).count();
        var targetGrants = state.destination().grants().stream().map(GrantKey::new).collect(Collectors.toSet());
        int duplicateGrants = operation == MERGE ? (int) data.grants().stream()
                .map(GrantKey::new).filter(targetGrants::contains).count() : 0;
        int treeGrants = (int) data.grants().stream().filter(g -> g.scope().equals("DEPARTMENT_TREE")).count();
        int groupMembers = (int) data.groups().stream().filter(g -> g.actionCode() == null).count();
        return new DepartmentImpact(operation, state.source().name(),
                state.target() == null ? null : state.target().name(), state.subtree().size(), plan.depth(),
                (int) data.members().stream().map(Member::employee).distinct().count(), data.members().size(),
                receivers, duplicates, (int) data.managers().stream().map(Link::employee).distinct().count(),
                data.followers().size(), data.roles().size(), data.grants().size(), duplicateGrants, treeGrants,
                groupMembers, data.groups().size() - groupMembers, state.copyName(),
                plan.conflicts(), plan.conflicts().isEmpty() ? confirmations.issue(state) : null);
    }

    public Long execute(String login, long id, Operation operation, Long targetId, String confirmation) {
        return writes.runIdentityChange(() -> {
            long actor = service.requireManagement(login);
            Plan plan = plan(actor, id, operation, targetId);
            if (!plan.conflicts().isEmpty()) throw ApiErrors.conflict(String.join("；", plan.conflicts()));
            State state = plan.state();
            confirmations.verify(confirmation, state);
            return switch (operation) {
                case COPY -> copy(state, targetId);
                case MERGE -> {
                    int order = lastOrder(state.siblings());
                    for (Department child : state.subtree()) {
                        if (Objects.equals(child.parentId(), id)) {
                            relations.moveChild(child.id(), targetId, ++order, actor);
                        }
                    }
                    relations.merge(id, targetId, actor);
                    remove(id);
                    yield targetId;
                }
                case DISABLE -> {
                    Set<Long> ids = state.subtree().stream().map(Department::id).collect(Collectors.toSet());
                    relations.disable(ids, targetId, actor);
                    yield id;
                }
                case DELETE -> {
                    remove(id);
                    yield null;
                }
            };
        });
    }

    private void remove(long id) {
        if (!departments.delete(id)) throw ApiErrors.conflict("部门已发生变化");
    }

    private Plan plan(long actor, long id, Operation operation, Long targetId) {
        var tree = new DepartmentTree(departments.findAll());
        var source = tree.get(id);
        var target = targetId == null ? null : tree.get(targetId);
        var levels = tree.levels(id);
        var subtree = levels.keySet().stream().map(tree::get).toList();
        var conflicts = new ArrayList<String>();
        if (target != null && !target.enabled()) conflicts.add("目标部门已停用");
        if ((operation == MERGE || operation == DISABLE) && levels.containsKey(targetId)) {
            conflicts.add("目标不能是当前部门或其下级");
        }

        Set<Long> affectedIds = operation == DISABLE ? levels.keySet() : Set.of(id);
        Snapshot affected = operation == COPY ? Snapshot.empty() : relations.read(affectedIds);
        Snapshot destination = target != null && (operation == MERGE || operation == DISABLE)
                ? relations.read(Set.of(target.id())) : Snapshot.empty();
        var siblings = operation == COPY || operation == MERGE ? tree.children(targetId) : List.<Department>of();
        var names = siblings.stream().map(Department::name).collect(Collectors.toSet());
        String copyName = null;
        switch (operation) {
            case MERGE -> {
                if (target == null) conflicts.add("请选择合并目标部门");
                for (var child : tree.children(id)) {
                    if (names.contains(child.name())) conflicts.add("目标下已有同名部门「" + child.name() + "」");
                }
                if ((long) lastOrder(siblings) + tree.children(id).size() > Integer.MAX_VALUE) {
                    conflicts.add("目标下的排序值已达上限，请先调整顺序");
                }
            }
            case DISABLE -> {
                if (!source.enabled()) conflicts.add("该部门已经停用");
                if (target == null && affected.members().stream().anyMatch(m -> m.active() && m.primary())) {
                    conflicts.add("请选择接收在职员工的启用部门");
                }
            }
            case DELETE -> {
                if (target != null) throw ApiErrors.badRequest("删除无需指定目标");
                if (!tree.children(id).isEmpty()) conflicts.add("该部门存在子部门，无法删除");
                if (!affected.groups().isEmpty()) conflicts.add("请先移除权限组的部门成员及指定范围");
                if (!affected.members().isEmpty() || !affected.roles().isEmpty() || !affected.grants().isEmpty()) {
                    conflicts.add("请先处理员工任职、所属角色和角色授权");
                }
            }
            case COPY -> {
                copyName = uniqueName(source.name(), names);
                if (lastOrder(siblings) == Integer.MAX_VALUE) conflicts.add("请先调整目标部门下的排序");
            }
        }
        if (operation == MERGE || operation == DISABLE) {
            authorizeTransfers(actor, operation, affected);
            if (!affected.groups().isEmpty() || !destination.groups().isEmpty()) access.requireAdministrator(actor);
            if (target != null && !roles.isActiveAdministrator(actor)) {
                if (operation == MERGE) access.guardTreeChange(actor, source.parentId(), target.id());
                var moving = affected.members().stream().filter(m -> m.primary() && m.active())
                        .map(Member::employee).collect(Collectors.toSet());
                access.guardEmployeeGroups(actor, moving, true);
            }
        }
        State state = new State(actor, operation, source, target, subtree, siblings, affected, destination, copyName);
        return new Plan(state, levels.values().stream().mapToInt(Integer::intValue).max().orElse(1), conflicts);
    }

    private void authorizeTransfers(long actor, Operation operation, Snapshot data) {
        if (roles.isActiveAdministrator(actor)) return;
        if (!data.members().isEmpty()) {
            access.requireCompany(actor, EMPLOYEE_MANAGE);
            var employees = data.members().stream().map(Member::employee).collect(Collectors.toSet());
            if (roles.hasAnyAdministratorGrant(employees)) access.requireAdministrator(actor);
        }
        var roleIds = new HashSet<Long>();
        if (operation == MERGE && !data.roles().isEmpty()) {
            access.requireCompany(actor, ROLE_MANAGE);
            roleIds.addAll(data.roles());
        }
        if (operation == MERGE) {
            access.guardRoles(actor, data.grants().stream().map(DepartmentRelations.Grant::role).collect(Collectors.toSet()));
        }
        if (!data.grants().isEmpty()) {
            access.requireCompany(actor, ROLE_ASSIGN);
            data.grants().forEach(grant -> roleIds.add(grant.role()));
        }
        if (!roleIds.isEmpty()) access.requireDelegable(actor, roles.findRolePermissions(roleIds));
    }

    private int lastOrder(List<Department> siblings) {
        return siblings.isEmpty() ? 0 : siblings.getLast().sortOrder();
    }

    private String uniqueName(String original, Set<String> names) {
        if (!names.contains(original)) return original;
        for (int i = 1; ; i++) {
            String suffix = i == 1 ? "（复制）" : "（复制" + i + "）";
            int keep = Math.min(original.codePointCount(0, original.length()), 128 - suffix.length());
            String name = original.substring(0, original.offsetByCodePoints(0, keep)) + suffix;
            if (!names.contains(name)) return name;
        }
    }

    private long copy(State state, Long targetId) {
        var newIds = new HashMap<Long, Long>();
        for (Department original : state.subtree()) {
            boolean root = original.id() == state.source().id();
            var clone = new Department(0, root ? targetId : newIds.get(original.parentId()),
                    Department.newCode(), root ? state.copyName() : original.name(), original.description(),
                    true, root ? lastOrder(state.siblings()) + 1 : original.sortOrder(), original.deptType(),
                    null, null, null, null);
            newIds.put(original.id(), departments.insert(clone, state.actor()));
        }
        return newIds.get(state.source().id());
    }
}
