"""Role management through two packaged servers sharing a disposable MySQL schema."""
import secrets
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urlencode

from super_admin import (DEFAULT_PASSWORD, configure_default_password, first_login, login,
                         request, server, sql, test_database)

PROJECT = 'project3X__bm'
SUGGEST = 'roles/suggested-code'
OPTIONS = 'roles/business-options'
READ = 'org.role.read'
MANAGE = 'org.role.manage'


def race(*calls):
    def status(call):
        try:
            call()
            return 200
        except AssertionError as error:
            # The HTTP helper raises (method, url, actual, expected) on a losing request.
            return error.args[0][2]

    with ThreadPoolExecutor(len(calls)) as pool:
        return sorted(pool.map(status, calls))


def verify(url, other, password):
    admin, second = login(url, 'admin', password), login(other, 'admin', password)
    request(url + '/org/roles', expected=401)
    assert sql("SELECT success FROM flyway_schema_history WHERE version='5'") == '1'
    assert admin(OPTIONS) == [dict(code=PROJECT, name='项目成员')]
    assert PROJECT not in {o['code'] for o in admin('permission-groups/objects')}
    assert not admin('roles')
    admin('roles/1',expected=404)
    admin('roles/1','DELETE',expected=404)
    admin('roles/0', expected=400)
    admin('roles/9999', expected=404)
    admin('roles?roleType=UNKNOWN', expected=400)

    def create(**kwargs):
        return admin('roles', 'POST', kwargs, 201)['role']

    def search(**filters):
        return admin('roles?' + urlencode(filters))

    headers = {}
    assert admin(SUGGEST, response_headers=headers)['code'] == 'roleApi1'
    assert 'no-store' in headers['Cache-Control']
    standard = create(code='roleApi2', name='标准角色')
    assert standard['roleType'] == 'STANDARD' and standard['businessCode'] is None
    with ThreadPoolExecutor(6) as pool:
        codes = list(pool.map(lambda client: client(SUGGEST)['code'], [admin, second] * 6))
    assert set(codes) == {f'roleApi{i}' for i in range(3, 15)}

    body = dict(code='  ROLE_%  ', name=' 项目经理 ', description='项目管理',
                roleType='BUSINESS', businessCode=PROJECT, permissionCodes=[])
    headers = {}
    result = admin('roles', 'POST', body, 201, response_headers=headers)
    role = result['role']
    rid = role['id']
    path = f'roles/{rid}'
    assert headers['Location'].endswith('/api/org/' + path) and admin(path) == result
    assert not result['permissionCodes'] and not role['builtin'] and not role['isSys'] and role['enabled']
    assert role['code'] == 'ROLE_%' and role['name'] == '项目经理'
    assert role['businessCode'] == PROJECT and role['businessName'] == '项目成员'
    assert role['createdBy'] == role['updatedBy'] == 1 and role['createdAt'] == role['updatedAt']
    for word in ['项目', 'OLE', '_', '%']:
        assert search(roleType='BUSINESS', keyword=word) == [role]
    assert search(keyword='%') == [role] and not search(keyword='项目', roleType='STANDARD')
    assert admin('roles') == [standard, role]
    assert 'API 名称已存在' in admin('roles', 'POST', body, 409)['detail']
    assert race(lambda: admin('roles', 'POST', dict(body, code='RACE'), 201),
                lambda: second('roles', 'POST', dict(body, code='RACE'), 201)) == [200, 409]
    admin('roles', 'POST', dict(body, code='ORG_ADMIN'), 409)
    create(name='😀' * 10, code='x' * 64, roleType='STANDARD')
    for bad in [dict(name=' '), dict(name='名' * 11), dict(code='x' * 65), dict(code='  '),
                dict(roleType='STANDARD'), dict(roleType=1), dict(roleType='INVALID'),
                dict(businessCode=None), dict(businessCode='project3X'), dict(businessCode='other'),
                dict(permissionCodes=[READ]), dict(permissionCodes=None), dict(enabled=False),
                dict(isSys=True), dict(builtin=True), dict(updatedBy=2), dict(businessName='项目成员')]:
        admin('roles', 'POST', {**body, 'code': 'INVALID', **bad}, 400)
    sql("UPDATE sys_object SET name='成员新名称' WHERE code='project3X__bm'")
    assert admin(path)['role']['businessName'] == '成员新名称'
    sql("UPDATE sys_object SET name='项目成员', parent_code=NULL WHERE code='project3X__bm'")
    assert admin(OPTIONS) == []
    admin('roles', 'POST', dict(body, code='STALE'), 400)
    sql("UPDATE sys_object SET parent_code='project3X' WHERE code='project3X__bm'")
    print('PASS: API shape, business directory, validation, concurrent suggestions and duplicate submission')

    sql("""INSERT INTO iam_role(code,name,role_type,is_sys) VALUES
           ('OLD','这是一个历史超长组织角色名称',NULL,0),
           ('UNKNOWN','未知分类',99,0),('SYS','系统角色',1,1),('REF','待核实',NULL,0);
           INSERT INTO crm_project(id) VALUES(1);
           INSERT INTO crm_project_member(master_id,business_roles_bm_id)
           SELECT 1,id FROM iam_role WHERE code='REF'""")
    old = search(keyword='OLD')[0]
    assert old in search(roleType='STANDARD')
    for code in ['UNKNOWN', 'REF']:
        assert search(keyword=code)[0]['roleType'] is None
        assert not search(roleType='STANDARD', keyword=code)
    for protected in [search(keyword='SYS')[0]]:
        target = 'roles/' + str(protected['id'])
        admin(target, 'PUT', dict(code=protected['code'], name='改名', permissionCodes=[]), 409)
        admin(target, 'PATCH', dict(version='1', name='改名'), 409)
        admin(target, 'DELETE', expected=409)
    assert admin('roles/' + str(old['id']), 'PATCH',
                 dict(version='1', name=old['name'], description='历史'))['role']['name'] == old['name']
    admin('roles','POST',dict(name='超管副本',code='BAD',copyFromRoleId=1),404)
    copy = create(name='普通副本',code='COPY',copyFromRoleId=standard['id'])
    assert copy['id'] != 1 and not copy['isSys'] and not copy['builtin']
    assert admin('roles/' + str(copy['id']))['permissionCodes'] == []
    admin('roles', 'POST', dict(name='副本', code='BAD', copyFromRoleId=standard['id'], permissionCodes=[READ]), 400)
    admin('roles', 'POST', dict(name='副本', code='BAD', copyFromRoleId=9999), 404)
    print('PASS: legacy classification, protected roles and copying without grants')

    for bad in [dict(version='1'), dict(name='无版本'), dict(version='0', name='错'),
                dict(version='9999999999999999999', name='错'), dict(version='1', name=None), dict(version='1', name='  ')]:
        admin(path, 'PATCH', bad, 400)
    for key in ['code', 'roleType', 'businessCode', 'enabled', 'permissionCodes', 'updatedBy']:
        admin(path, 'PATCH', {'version': '1', 'name': '改名', key: None}, 400)
    assert race(lambda: admin(path, 'PATCH', dict(version='1', name='经理甲')),
                lambda: second(path, 'PATCH', dict(version='1', name='经理乙'))) == [200, 409]
    changed = admin(path)['role']
    assert changed['description'] == role['description'] and changed['version'] == '2'
    assert changed['updatedAt'] != role['updatedAt']
    full = dict(code=role['code'], name=changed['name'], enabled=False, permissionCodes=[READ], description='保留')
    admin(path, 'PUT', dict(full, version='1'), 409)
    admin(path, 'PUT', dict(full, roleType='STANDARD'), 400)
    admin(path, 'PUT', dict(full, code='CHANGED'), 409)
    assert admin(path, 'PUT', full)['role']['version'] == '3'
    admin(path, 'PATCH', dict(version='2', description=None), 409)
    edited = admin(path, 'PATCH', dict(version='3', description=None))
    assert edited['permissionCodes'] == [READ] and not edited['role']['enabled']
    assert edited['role']['description'] is None and edited['role']['businessCode'] == PROJECT
    assert edited['role'] in admin('roles')
    print('PASS: partial update, explicit null, complete PUT and two-instance optimistic locking')

    configure_default_password()
    dept = admin('departments', 'POST', dict(name='研发部'), 201)['id']
    employee = admin('employees', 'POST', dict(name='管理员', employmentStatus='ACTIVE',
                                              primaryDepartmentId=dept), 201)['employee']['id']
    emp = f'employees/{employee}'
    admin(emp + '/account', 'PUT', dict(loginName='staff', status='ACTIVE'))
    staff = login(url, 'staff', first_login(url, 'staff', DEFAULT_PASSWORD))
    grants = emp + '/roles'
    manager = create(name='授权测试', code='LIMITED', permissionCodes=[MANAGE])
    company = dict(scopeType='COMPANY', roleId=manager['id'])
    local = admin(grants, 'POST', dict(roleId=manager['id'], scopeType='DEPARTMENT', departmentId=dept), 201)
    staff(SUGGEST, expected=403)
    admin(grants + '/' + str(local['id']), 'DELETE', expected=204)
    admin(grants, 'POST', company, 201)
    staff('roles', expected=403)
    assert staff(OPTIONS)[0]['code'] == PROJECT
    staff('roles', 'POST', dict(copyFromRoleId=1, code='UNAUTHORIZED', name='副本'), 403)
    staff('roles', 'POST', dict(code='UNAUTHORIZED', name='角色', permissionCodes=[READ]), 403)
    staff(path, 'PATCH', dict(name='越权', version='4'), 403)
    staff(path, 'DELETE', expected=403)
    managed = staff('roles', 'POST', dict(name='普通', code='NORMAL'), 201)['role']
    assert managed['createdBy'] == managed['updatedBy'] == employee
    audited = staff('roles/' + str(standard['id']), 'PATCH', dict(version='1', name='标准更新'))['role']
    assert audited['createdBy'] == 1 and audited['updatedBy'] == employee
    legacy = create(code='DISABLED', name='旧客户端创建的超长角色名称', enabled=False, permissionCodes=[READ])
    assert not legacy['enabled'] and legacy['roleType'] == 'STANDARD'
    assert admin('roles/' + str(legacy['id']))['permissionCodes'] == [READ]
    admin('roles/' + str(manager['id']), 'PUT', dict(code='LIMITED', name='只读', permissionCodes=[READ]))
    assert staff('roles')
    for endpoint in [OPTIONS, SUGGEST]:
        staff(endpoint, expected=403)
    staff(path, 'PATCH', dict(version='4', name='越权'), 403)
    staff(path, 'DELETE', expected=403)
    print('PASS: only company-level permissions count, delegable limits and fresh authorization')

    sql(f"""INSERT INTO iam_employee_role(employee_id,role_id,scope_type) VALUES({employee},{rid},'COMPANY');
            INSERT INTO crm_project_member(master_id,business_roles_bm_id) VALUES(1,{rid});
            INSERT INTO iam_permission_group(code,name,enabled) VALUES('inactive','停用组',0);
            INSERT INTO iam_group_member(group_id,role_id) VALUES(LAST_INSERT_ID(),{rid});
            INSERT INTO iam_role_follow_up(role_id,follower_id) VALUES({rid},{employee})""")
    admin(path, 'PATCH', dict(name='已分配角色', version='4'))
    assert any(r['roleId'] == rid and r['roleName'] == '已分配角色' for r in admin(grants))
    copied = create(name='角色副本', code='COPY_BIZ', copyFromRoleId=rid, roleType='BUSINESS', businessCode=PROJECT)
    assert copied['enabled'] and copied['id'] != rid and copied['businessCode'] == PROJECT
    for table in ['iam_employee_role', 'iam_group_member', 'iam_role_follow_up', 'iam_role_permission']:
        assert sql(f"SELECT COUNT(*) FROM {table} WHERE role_id={copied['id']}") == '0'
    for ref, cleanup in [('员工', f'DELETE FROM iam_employee_role WHERE role_id={rid}'),
                         ('项目成员', f'DELETE FROM crm_project_member WHERE business_roles_bm_id={rid}'),
                         ('权限组', f'DELETE FROM iam_group_member WHERE role_id={rid}')]:
        assert ref in admin(path, 'DELETE', expected=409)['detail']
        sql(cleanup)
    # Force a late foreign-key failure after permission cleanup, then check rollback.
    sql(f"""CREATE TABLE extra_reference (role_id BIGINT,
            FOREIGN KEY (role_id) REFERENCES iam_role(id)) ENGINE=InnoDB;
            INSERT INTO extra_reference VALUES({rid})""")
    assert '业务数据' in admin(path, 'DELETE', expected=409)['detail']
    assert admin(path)['permissionCodes'] == [READ]
    sql('DROP TABLE extra_reference')
    assert admin(path, 'DELETE', expected=204) is None
    admin(path, 'DELETE', expected=404)
    admin(path, expected=404)
    for table in ['iam_role_permission', 'iam_role_follow_up']:
        assert sql(f'SELECT COUNT(*) FROM {table} WHERE role_id={rid}') == '0'

    contested = copied['id']
    outcomes = race(lambda: admin(f'roles/{contested}', 'DELETE', expected=204),
                    lambda: second(grants, 'POST', dict(roleId=contested, scopeType='COMPANY'), 201))
    assert outcomes in ([200, 404], [200, 409])
    exists = sql(f'SELECT COUNT(*) FROM iam_role WHERE id={contested}')
    assert sql(f'SELECT COUNT(*) FROM iam_employee_role WHERE role_id={contested}') == exists
    print('PASS: all delete guards, transactional rollback, cascade cleanup and concurrent assignment')


if __name__ == '__main__':
    with test_database(), tempfile.TemporaryDirectory() as home:
        secret = secrets.token_urlsafe(24)
        with server(Path(home), secret) as first, server(Path(home)) as second:
            verify(first, second, secret)
