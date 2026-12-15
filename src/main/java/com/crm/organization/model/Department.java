package com.crm.organization.model;

import java.time.LocalDateTime;
import java.util.UUID;

public record Department(long id, Long parentId, String code, String name, String description,
                         boolean enabled, int sortOrder, String deptType, Long createdBy, Long updatedBy,
                         LocalDateTime createdAt, LocalDateTime updatedAt) {
    public static String newCode() {
        return "D" + UUID.randomUUID().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
    }
}
