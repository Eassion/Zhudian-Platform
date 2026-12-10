package com.crm.organization.model;

public record Department(long id, Long parentId, String code, String name,
                         String description, boolean enabled, int sortOrder) {}
