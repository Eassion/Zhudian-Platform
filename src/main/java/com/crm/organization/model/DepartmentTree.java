package com.crm.organization.model;

import com.crm.common.exception.ApiErrors;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 一次读取并保留同级顺序。复制使用操作前的快照，即使目标位于源子树内也只复制一次。
public final class DepartmentTree {
    private final Map<Long, Department> nodes = new HashMap<>();
    private final Map<Long, List<Department>> children = new HashMap<>();

    public DepartmentTree(List<Department> ordered) {
        for (Department node : ordered) {
            nodes.put(node.id(), node);
            children.computeIfAbsent(node.parentId(), ignored -> new ArrayList<>()).add(node);
        }
    }

    public Department get(long id) {
        Department node = nodes.get(id);
        if (node == null) throw ApiErrors.notFound("部门不存在");
        return node;
    }

    public List<Department> children(Long parent) {
        return children.getOrDefault(parent, List.of());
    }

    public Map<Long, Integer> levels(long root) {
        get(root);
        var result = new LinkedHashMap<Long, Integer>();
        var queue = new java.util.ArrayDeque<Long>();
        queue.add(root);
        result.put(root, 1);
        while (!queue.isEmpty()) {
            long parent = queue.remove();
            for (var child : children(parent)) {
                if (result.put(child.id(), result.get(parent) + 1) != null) {
                    throw ApiErrors.conflict("部门层级存在循环");
                }
                queue.add(child.id());
            }
        }
        return result;
    }
}
