package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import java.time.LocalDate;
import com.crm.organization.model.EmployeeModels.EmployeeType;

@TableName("org_employee")
public class EmployeeEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long accountId;
    private String employeeNo;
    private String name;
    private Long managerId;
    private String jobTitle;
    private EmploymentStatus employmentStatus;
    private LocalDate entryDate;
    private String phone;
    private boolean phoneStatus;
    private boolean isOuter;
    private String email;

    private Long createdBy;
    private Long updatedBy;

    protected EmployeeEntity() {}

    public EmployeeEntity(Employee input, long actor) {
        createdBy = actor;
        updatedBy = actor;
        employeeNo = input.employeeNo();
        name = input.name();
        managerId = input.managerId();
        jobTitle = input.jobTitle();
        employmentStatus = input.employmentStatus();
        entryDate = input.entryDate();
        phone = input.phone();
        phoneStatus = input.phoneHidden();
        isOuter = input.employeeType() == EmployeeType.EXTERNAL;
        email = input.email();
    }

    public Long getUpdatedBy() {
        return updatedBy;
    }

    public Long getId() {
        return id;
    }

    public Long getAccountId() {
        return accountId;
    }

    public String getEmployeeNo() {
        return employeeNo;
    }

    public String getName() {
        return name;
    }

    public Long getManagerId() {
        return managerId;
    }

    public String getJobTitle() {
        return jobTitle;
    }

    public EmploymentStatus getEmploymentStatus() {
        return employmentStatus;
    }

    public LocalDate getEntryDate() {
        return entryDate;
    }

    public String getPhone() {
        return phone;
    }

    public boolean getPhoneStatus() { return phoneStatus; }
    public boolean getIsOuter() { return isOuter; }

    public String getEmail() {
        return email;
    }

    public Employee toModel() {
        return new Employee(id, employeeNo, name, managerId, jobTitle, employmentStatus, entryDate,
                phoneStatus ? null : phone, email, phoneStatus, isOuter ? EmployeeType.EXTERNAL : EmployeeType.INTERNAL);
    }
}
