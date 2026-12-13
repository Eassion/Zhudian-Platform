-- 先检查下列查询结果。如有重复，先核实并更正员工邮箱，再执行后续语句。
SELECT TRIM(email) COLLATE utf8mb4_0900_as_ci AS login_email, COUNT(*) AS employees
FROM org_employee
WHERE NULLIF(TRIM(email), '') IS NOT NULL
GROUP BY login_email HAVING COUNT(*) > 1;

UPDATE org_employee SET email = NULLIF(LOWER(TRIM(email)), '') WHERE email IS NOT NULL;
ALTER TABLE org_employee
    MODIFY email VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_ci,
    ADD UNIQUE KEY uq_org_employee_email (email);
