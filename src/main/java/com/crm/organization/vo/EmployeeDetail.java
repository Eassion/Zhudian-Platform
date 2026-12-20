package com.crm.organization.vo;

import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.Membership;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.util.List;
import java.util.Map;

public record EmployeeDetail(Profile employee, List<Membership> departments,
                             @JsonAnyGetter Map<String, Object> summaries) {
    public static EmployeeDetail receipt(long id) {
        var minimal = new Employee(id, null, null, null, null, null, null, null, null, false, null);
        return new EmployeeDetail(new Profile(minimal, null), List.of(), Map.of());
    }

    public record Profile(@JsonUnwrapped Employee fields, String managerName) {}
}
