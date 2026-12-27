package com.crm.organization.vo;

import com.crm.organization.dto.DepartmentRequests.Operation;
import java.util.List;

public record DepartmentImpact(Operation operation, String sourceName, String targetName,
                               int departmentCount, int depth, int employeeCount, int membershipCount,
                               int receiverCount, int duplicateMemberships, int managerCount,
                               int followerCount, int ownedRoleCount, int grantCount, int duplicateGrants,
                               int treeGrantCount, int groupMemberCount, int groupScopeCount,
                               String copyName, List<String> conflicts, String confirmation) {}
