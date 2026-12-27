package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.DepartmentInput;
import com.crm.organization.dto.DepartmentRequests.Order;
import com.crm.organization.model.Department;
import com.crm.organization.model.DepartmentTree;
import com.crm.organization.repository.DepartmentPeople;
import com.crm.organization.repository.DepartmentRepository;
import com.crm.organization.vo.DepartmentDetail;
import com.crm.organization.vo.DepartmentDetail.Candidate;
import com.crm.organization.vo.DepartmentDetail.Person;
import com.crm.organization.vo.DepartmentNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.crm.organization.service.OrganizationAccess.DEPARTMENT_MANAGE;
import static com.crm.organization.service.OrganizationAccess.DEPARTMENT_READ;

@Service
public class DepartmentService {
    private final DepartmentRepository departments;
    private final DepartmentPeople people;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;

    DepartmentService(DepartmentRepository departments, DepartmentPeople people,
                      OrganizationAccess access, OrganizationWrites writes) {
        this.departments = departments;
        this.people = people;
        this.access = access;
        this.writes = writes;
    }

    @Transactional(readOnly = true)
    public List<DepartmentNode> tree(String login, boolean includeDisabled) {
        var nodes = new LinkedHashMap<Long, DepartmentNode>();
        for (var d : list(login, null, true, includeDisabled ? null : true, "")) {
            nodes.put(d.id(), new DepartmentNode(d, new ArrayList<>()));
        }
        var roots = new ArrayList<DepartmentNode>();
        for (var node : nodes.values()) {
            var parent = nodes.get(node.department().parentId());
            if (parent == null) roots.add(node);
            else parent.children().add(node);
        }
        return roots;
    }

    @Transactional(readOnly = true)
    public List<Department> list(String login, Long id, boolean includeChildren, Boolean enabled, String keyword) {
        var scope = access.scope(access.employeeId(login), DEPARTMENT_READ);
        if (id != null && !scope.includes(id)) throw ApiErrors.notFound("部门不存在或不在可见范围内");
        var all = departments.findAll();
        var visible = all.stream().filter(d -> scope.includes(d.id()));
        if (id != null) {
            var tree = new DepartmentTree(all);
            tree.get(id);
            Set<Long> selected = includeChildren ? tree.levels(id).keySet() : Set.of(id);
            visible = visible.filter(d -> selected.contains(d.id()));
        }
        String match = keyword.strip();
        return visible
                .filter(d -> enabled == null || d.enabled() == enabled)
                .filter(d -> d.code().contains(match) || d.name().contains(match)).toList();
    }

    @Transactional(readOnly = true)
    public DepartmentDetail get(String login, long id) {
        var scope = access.scope(access.employeeId(login), DEPARTMENT_READ);
        if (!scope.includes(id)) throw ApiErrors.notFound("部门不存在或不在可见范围内");
        var node = requireDepartment(id);
        int level = people.level(id);
        boolean showParent = node.parentId() != null && scope.includes(node.parentId());
        return new DepartmentDetail(node, showParent ? requireDepartment(node.parentId()).name() : null,
                showParent ? level - 1 : null, level, people.name(node.createdBy()), people.name(node.updatedBy()),
                people.managers(id));
    }

    public Department create(String login, DepartmentInput input) {
        return writes.runIdentityChange(() -> {
            long actor = requireManagement(login);
            if (input.parentId() != null) requireEnabled(input.parentId());
            String code = input.code() == null || input.code().isBlank() ? Department.newCode() : input.code().strip();
            int order = input.sortOrder() != null ? input.sortOrder() : nextOrder(input.parentId());
            Department node = build(0, input, code, !Boolean.FALSE.equals(input.enabled()), order, "DEPARTMENT");
            return requireDepartment(departments.insert(node, actor));
        });
    }

    public Department update(String login, long id, DepartmentInput input) {
        return writes.runIdentityChange(() -> {
            long actor = requireManagement(login);
            Department old = requireDepartment(id);
            boolean enabled = input.enabled() == null ? old.enabled() : input.enabled();
            if (old.enabled() && !enabled) throw ApiErrors.conflict("请先预览影响，再通过停用操作确认");
            boolean moved = !Objects.equals(input.parentId(), old.parentId());
            if (input.parentId() != null && (enabled || moved)) requireEnabled(input.parentId());
            if (enabled && (moved || !old.enabled())) access.guardTreeChange(actor, old.enabled() ? old.parentId() : null, input.parentId());
            HierarchyChecks.checkHierarchy(id, input.parentId(), parent -> requireDepartment(parent).parentId());
            String code = input.code() == null || input.code().isBlank() ? old.code() : input.code().strip();
            int order = input.sortOrder() != null ? input.sortOrder() : moved ? nextOrder(input.parentId()) : old.sortOrder();
            departments.update(build(id, input, code, enabled, order, old.deptType()), actor);
            return requireDepartment(id);
        });
    }

    private int nextOrder(Long parent) {
        int last = departments.lastOrder(parent);
        return last == Integer.MAX_VALUE ? last : last + 1;
    }

    private Department build(long id, DepartmentInput input, String code, boolean enabled, int order, String type) {
        return new Department(id, input.parentId(), code, input.name().strip(), input.description(), enabled, order,
                input.deptType() == null ? type : input.deptType(), null, null, null, null);
    }

    public void sort(String login, Order order) {
        writes.runIdentityChange(() -> {
            long actor = requireManagement(login);
            var tree = new DepartmentTree(departments.findAll());
            var parents = new HashSet<Long>();
            for (var group : order.groups()) {
                if (!parents.add(group.parentId())) throw ApiErrors.badRequest("同一上级只可提交一次");
                var siblings = tree.children(group.parentId()).stream().map(Department::id).toList();
                if (group.originalIds() != null && !siblings.equals(group.originalIds())) {
                    throw ApiErrors.conflict("部门顺序已变化，请刷新重试");
                }
                if (siblings.size() != group.ids().size() || !new HashSet<>(group.ids()).containsAll(siblings)) {
                    throw ApiErrors.badRequest("需提交同一上级下的全部部门，不可重复或跨级排序");
                }
                int index = 0;
                for (long id : group.ids()) departments.reorder(id, ++index, actor);
            }
            return null;
        });
    }

    @Transactional(readOnly = true)
    public List<Candidate> candidates(String login, long id, String keyword) {
        requireManagement(login);
        requireEnabled(id);
        return people.candidates(id, keyword);
    }

    public List<Person> setManagers(String login, long id, List<Long> ids) {
        return writes.runIdentityChange(() -> {
            long actor = requireManagement(login);
            requireEnabled(id);
            var candidates = people.candidates(id, "").stream().map(Candidate::id).collect(Collectors.toSet());
            if (new HashSet<>(ids).size() != ids.size() || !candidates.containsAll(ids)) {
                throw ApiErrors.badRequest("主管必须是本部门在职的主属或兼职员工，且不可重复");
            }
            people.replace(id, ids, actor);
            return people.managers(id);
        });
    }

    long requireManagement(String login) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, DEPARTMENT_MANAGE);
        return actor;
    }

    Department requireDepartment(long id) {
        return departments.findById(id).orElseThrow(() -> ApiErrors.notFound("部门不存在"));
    }

    void requireEnabled(long id) {
        if (!requireDepartment(id).enabled()) throw ApiErrors.conflict("请选用已启用的部门");
    }
}
