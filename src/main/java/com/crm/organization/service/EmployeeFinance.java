package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.repository.EmployeeRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.util.Set;

import static com.crm.organization.service.OrganizationAccess.*;

@Service
public class EmployeeFinance {
    private final JdbcClient jdbc;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;
    private final EmployeeRepository employees;

    EmployeeFinance(JdbcClient jdbc, OrganizationAccess access, OrganizationWrites writes, EmployeeRepository employees) {
        this.jdbc = jdbc;
        this.access = access;
        this.writes = writes;
        this.employees = employees;
    }

    public record Finance(long employeeId, String bank, String bankAccount, String loanAmount, String refundAmount,
                          String accumulativeDeductionAmount, String balance) {}

    private void check(String login, long id, String permission) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, permission);
        employees.findVisibleById(id, access.scope(actor, EMPLOYEE_READ))
                .orElseThrow(() -> ApiErrors.notFound("员工不存在或不在可见范围内"));
    }

    @Transactional(readOnly = true)
    public Finance get(String login, long id) {
        check(login, id, FINANCE_READ);
        return jdbc.sql("""
                SELECT bank,bank_account,loan_amount,refund_amount,accumulative_deduction_amount,balance
                FROM org_employee_finance WHERE employee_id=?
                """).param(id).query((r,n) -> new Finance(id, r.getString(1), mask(r.getString(2)),
                r.getBigDecimal(3).toPlainString(), r.getBigDecimal(4).toPlainString(),
                r.getBigDecimal(5).toPlainString(), r.getBigDecimal(6).toPlainString()))
                .optional().orElseThrow(() -> ApiErrors.notFound("尚未建立财务资料"));
    }

    private static String mask(String number) {
        if (number == null) return null;
        return number.length() <= 4 ? "****" : "*".repeat(number.length() - 4) + number.substring(number.length() - 4);
    }

    public void save(String login, long id, JsonNode body) {
        if (!body.isObject() || !Set.of("bank", "bankAccount").containsAll(body.propertyNames())) {
            throw ApiErrors.badRequest("仅支持开户行和银行账号");
        }
        String bank = text(body, "bank", 255);
        String number = body.has("bankAccount") ? text(body, "bankAccount", 128) : null;
        if (number != null && (number.contains("*") || number.contains("＊"))) throw ApiErrors.badRequest("不能保存掩码账号");
        writes.runIdentityChange(() -> {
            check(login, id, FINANCE_MANAGE);
            if (number == null) {
                if (!jdbc.sql("SELECT EXISTS(SELECT 1 FROM org_employee_finance WHERE employee_id=?)")
                        .param(id).query(Boolean.class).single()) throw ApiErrors.badRequest("首次保存请提供银行账号");
                jdbc.sql("UPDATE org_employee_finance SET bank=? WHERE employee_id=?").params(bank, id).update();
            } else {
                jdbc.sql("""
                        INSERT INTO org_employee_finance(employee_id,bank,bank_account) VALUES(?,?,?)
                        ON DUPLICATE KEY UPDATE bank=?,bank_account=?
                        """).params(id, bank, number, bank, number).update();
            }
            return null;
        });
    }

    private String text(JsonNode body, String key, int length) {
        JsonNode value = body.path(key);
        if (!value.isString() || value.asString().isBlank() || value.asString().length() > length) {
            throw ApiErrors.badRequest("请检查银行资料格式和长度");
        }
        return value.asString().strip();
    }
}
