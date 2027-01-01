package com.crm.organization.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class ObjectCatalog {
    private ObjectCatalog() {}

    public enum SortBy { name, code }
    public enum Direction { ASC, DESC }

    public record Node(String code, String name, String objectType, String parentCode, String icon, String iconColor,
                       Long updatedBy, LocalDateTime updatedAt, List<Node> children) {}

    public record Info(String code, String name, String objectType, String parentCode,
                       String icon, String iconColor, String description, String developmentStatus,
                       Long createdBy, LocalDateTime createdAt, Long updatedBy, LocalDateTime updatedAt) {}

    public record Field(String name, String fieldType, String apiName, String description, Boolean isTitle) {}

    public record BusinessType(String name, String description, Boolean enabled,
                               Long createdBy, LocalDateTime createdAt, Long updatedBy, LocalDateTime updatedAt) {}

    public record Relation(String objectCode, String objectName, String relationType,
                           String fieldName, String fieldApiName, String deleteRule) {}

    public record Relations(List<Relation> upstream, List<Relation> downstream) {}
}
