package com.crm.organization.vo;

import com.crm.organization.model.Department;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;

public record DepartmentDetail(@JsonUnwrapped Department department, String parentName, Integer parentLevel,
                               int orgLevel, String createdByName, String updatedByName, List<Person> managers) {
    public record Person(long id, String name) {}
    public record Candidate(long id, String name, String employeeNo, boolean primary) {}
}
