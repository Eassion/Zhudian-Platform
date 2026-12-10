package com.crm.organization.vo;

import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.Membership;

import java.util.List;

public record EmployeeDetail(Employee employee, List<Membership> departments) {}
