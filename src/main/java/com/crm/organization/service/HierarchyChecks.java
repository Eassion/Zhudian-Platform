package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;

import java.util.HashSet;
import java.util.function.Function;

final class HierarchyChecks {
    private HierarchyChecks() {}

    static void checkHierarchy(long id, Long parentId, Function<Long, Long> parentLookup) {
        var seen = new HashSet<Long>();
        seen.add(id);
        while (parentId != null) {
            if (!seen.add(parentId)) {
                throw ApiErrors.conflict("此调整会导致层级循环");
            }
            parentId = parentLookup.apply(parentId);
        }
    }
}
