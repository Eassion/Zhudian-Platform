package com.crm.organization.vo;

import com.crm.organization.model.RoleModels.Role;

import java.util.Set;

public record RoleDetail(Role role, Set<String> permissionCodes) {}
