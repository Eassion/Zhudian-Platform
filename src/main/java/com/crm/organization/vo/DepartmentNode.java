package com.crm.organization.vo;

import com.crm.organization.model.Department;

import java.util.List;

public record DepartmentNode(Department department, List<DepartmentNode> children) {}
