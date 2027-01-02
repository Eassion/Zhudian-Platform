"""Run after ./mvnw verify. Tests use the packaged API and a disposable MySQL schema."""
import secrets
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import quote, urlencode

from super_admin import configure_default_password, DEFAULT_PASSWORD, ENV, first_login, login, server, sql, test_database


def verify(url, password):
    admin = login(url, 'admin', password)

    def create(name, parent=None, **options):
        return admin('departments', 'POST', dict(name=name, parentId=parent, **options), 201)['id']

    def preview(source, action, target=None):
        return admin(f'departments/{source}/preview', 'POST', dict(operation=action, targetId=target))

    def confirm(source, action, target=None, token=None, expected=None):
        if token is None:
            impact = preview(source, action, target)
            assert not impact['conflicts'], impact['conflicts']
            token = impact['confirmation']
        path = f'departments/{source}'
        if action == 'DELETE':
            return admin(path, 'DELETE', expected=expected or 204, headers={'X-Department-Confirmation': token})
        return admin(path + '/' + action.lower(), 'POST', dict(targetId=target, confirmation=token),
                     expected or (201 if action == 'COPY' else 200))

    def employee(code, name, primary, *others):
        body = dict(employeeNo=code, name=name, primaryDepartmentId=primary, additionalDepartmentIds=others,
                    employmentStatus='ACTIVE')
        return admin('employees', 'POST', body, 201)['employee']['id']

    def managers(dept, ids, status=200):
        return admin(f'departments/{dept}/managers', 'PUT', dict(employeeIds=ids), status)

    def children(parent):
        return [item['id'] for item in admin('departments') if item['parentId'] == parent]

    root = create('筑电', deptType='COMPANY')
    source = create('业务一部', root)
    target = create('业务二部', root)
    other = create('综合部', root, code='OFFICE')
    sales = create('销售组', source)
    market = create('市场组', source)
    leaf = create('小组', market)
    root_detail = admin(f'departments/{root}')
    detail = admin(f'departments/{market}')
    assert root_detail['deptType'] == 'COMPANY' and root_detail['orgLevel'] == 1
    assert detail['parentName'] == '业务一部' and detail['parentLevel'] == 2 and detail['orgLevel'] == 3
    assert detail['createdBy'] == detail['updatedBy'] == 1 and detail['createdAt'] and detail['updatedAt']
    assert detail['createdByName'] == detail['updatedByName'] and detail['createdByName']
    assert detail['code'] and detail['deptType'] == 'DEPARTMENT'
    assert admin('departments?keyword=FFI')[0]['id'] == other
    query = urlencode(dict(departmentId=source, keyword='组'))
    assert len(admin('departments?' + query)) == 3
    assert not admin('departments?' + query + '&includeChildren=false')
    admin(f'departments/{source}', 'PUT', dict(name='业务一部', parentId=leaf), 409)
    admin(f'departments/{source}', 'PUT', dict(name='业务一部', parentId=root, enabled=False), 409)
    admin('departments', 'POST', dict(name='业务一部', parentId=root), 409)
    admin('departments', 'POST', dict(name='部门', deptType='INVALID'), 400)
    order = dict(parentId=root, ids=[other, source, target], originalIds=[source, target, other])
    suborder = dict(parentId=source, ids=[market, sales])
    admin('departments/order', 'PUT', dict(groups=[order, dict(parentId=source, ids=[other, sales])]), 400)
    assert children(root) == order['originalIds']
    admin('departments/order', 'PUT', dict(groups=[order, suborder]), 204)
    admin('departments/order', 'PUT', dict(groups=[order]), 409)
    assert children(source) == [market, sales]
    top = create('第二家公司', deptType='COMPANY')
    top_group = dict(parentId=None, originalIds=[root, top], ids=[top, root])
    admin('departments/order', 'PUT', dict(groups=[top_group]), 204)
    assert children(None) == [top, root]
    admin(f'departments/{top}', 'PUT', dict(name='分公司', parentId=other))
    assert admin(f'departments/{top}')['parentName'] == '综合部'
    confirm(top, 'DELETE')
    tree = admin('departments/tree')[0]['children']
    assert [n['department']['id'] for n in tree] == order['ids']
    assert tree[1]['children'][0]['children'][0]['department']['id'] == leaf
    print('PASS: filters, audit, hierarchy, atomic sibling ordering and stale order rejection')

    first = employee('E-01', '张三', source, target)
    second = employee('E-02', '李四', target, source)
    third = employee('E-03', '王五', leaf, other)
    fourth = employee('E-04', '赵六', other, source)
    left = employee('E-05', '离职员工', source)
    managers(source, [first, second, fourth, left])
    admin(f'employees/{left}', 'PUT', dict(employeeNo='E-05', name='离职员工', employmentStatus='LEFT'))
    admin(f'employees/{fourth}/departments', 'PUT', dict(primaryDepartmentId=other))
    assert sql(f'SELECT COUNT(*) FROM org_department_manager WHERE employee_id IN ({left},{fourth})') == '0'
    for invalid in [[first, first], [third], [left], [fourth]]:
        managers(source, invalid, 400)
    assert len(admin(f'departments/{source}')['managers']) == 2
    assert managers(source, []) == []
    assert len(managers(source, [first, second])) == 2
    candidates = f'departments/{source}/manager-candidates?keyword='
    assert admin(candidates + 'E-02')[0]['primary'] is False
    assert admin(candidates + quote('张'))[0]['id'] == first
    managers(target, [second])
    managers(leaf, [third])
    print('PASS: manager eligibility, search, replacement, transfer and departure')

    role = admin('roles', 'POST', dict(code='READER', name='只读', permissionCodes=['org.department.read']), 201)
    role_id = role['role']['id']
    sql(f'UPDATE iam_role SET department_id={source} WHERE id={role_id}')
    sql(f'INSERT INTO org_department_follow_up VALUES ({source},{first}),({target},{first}),({source},{third})')
    for dept, scope in [(source, 'DEPARTMENT'), (source, 'DEPARTMENT_TREE'), (target, 'DEPARTMENT')]:
        admin(f'employees/{first}/roles', 'POST', dict(roleId=role_id, scopeType=scope, departmentId=dept), 201)
    admin(f'employees/{first}/account', 'PUT', dict(loginName='reader', status='ACTIVE'))
    staff_password = first_login(url, 'reader', DEFAULT_PASSWORD)
    reader = login(url, 'reader', staff_password)
    reader(f'departments/{other}', expected=404)
    reader(f'departments/{source}/preview', 'POST', dict(operation='COPY'), 403)
    reader(f'departments/{source}/managers', 'PUT', dict(employeeIds=[]), 403)
    assert reader(f'departments/{source}').get('parentName') is None
    assert len(reader('departments')) == 5
    assert not preview(source, 'DELETE')['confirmation']
    admin(f'departments/{source}', 'DELETE', expected=409)
    impact = preview(source, 'COPY', root)
    assert impact['departmentCount'] == 4 and impact['depth'] == 3 and impact['copyName'] == '业务一部（复制）'
    confirm(source, 'COPY', other, impact['confirmation'], 409)
    confirm(source, 'COPY', root, 'wrong', 409)
    clone = confirm(source, 'COPY', root, impact['confirmation'])
    confirm(source, 'COPY', root, impact['confirmation'], 409)
    assert preview(source, 'COPY', root)['copyName'] == '业务一部（复制2）'
    copied = admin(f'departments?departmentId={clone}')
    assert len(copied) == 4 and children(children(clone)[0])
    assert [admin(f'departments/{i}')['name'] for i in children(clone)] == ['市场组', '销售组']
    assert len({d['code'] for d in admin('departments')}) == 11
    ids = ','.join(str(d['id']) for d in copied)
    for table in ['org_employee_department', 'org_department_manager', 'org_department_follow_up',
                  'iam_role', 'iam_employee_role']:
        assert sql(f'SELECT COUNT(*) FROM {table} WHERE department_id IN ({ids})') == '0'
    print('PASS: scope, confirmation binding, copy structure, generated codes, no copied relationships')

    # A duplicate code on a descendant forces an error after the new root was inserted.
    sql("""CREATE TRIGGER fail_copy BEFORE INSERT ON org_department FOR EACH ROW
            SET NEW.code = IF(NEW.name='市场组','OFFICE',NEW.code)""")
    confirm(source, 'COPY', other, expected=409)
    sql('DROP TRIGGER fail_copy')
    assert children(other) == []
    for bad in [None, source, leaf]:
        assert preview(source, 'MERGE', bad)['conflicts']
    collision = create('市场组', target)
    assert preview(source, 'MERGE', target)['conflicts']
    admin(f'departments/{collision}', 'DELETE', expected=409)
    confirm(collision, 'DELETE')
    admin(f'employees/{fourth}/departments', 'PUT',
          dict(primaryDepartmentId=other, additionalDepartmentIds=[source, target]))
    stale = preview(source, 'MERGE', target)
    managers(source, [first, fourth])
    confirm(source, 'MERGE', target, stale['confirmation'], 409)
    managers(source, [first, second])
    impact = preview(source, 'MERGE', target)
    assert impact['duplicateMemberships'] == 3 and impact['managerCount'] == 2
    assert impact['treeGrantCount'] == impact['duplicateGrants'] == 1
    assert impact['followerCount'] == impact['grantCount'] == 2 and impact['ownedRoleCount'] == 1
    # Fail the final delete and check the transaction restored moved children, grants and memberships.
    sql("""CREATE TRIGGER fail_merge BEFORE DELETE ON org_department FOR EACH ROW
           SIGNAL SQLSTATE '23000' SET MYSQL_ERRNO=1062, MESSAGE_TEXT='rollback'""")
    confirm(source, 'MERGE', target, impact['confirmation'], 409)
    sql('DROP TRIGGER fail_merge')
    assert children(source) == [market, sales]
    assert preview(source, 'MERGE', target)['grantCount'] == 2
    assert confirm(source, 'MERGE', target, impact['confirmation']) == target
    admin(f'departments/{source}', expected=404)
    assert children(target) == [market, sales] and children(market) == [leaf]
    assert sql(f'SELECT COUNT(*) FROM org_department_follow_up WHERE department_id={target}') == '2'
    assert sql(f'SELECT department_id FROM iam_role WHERE id={role_id}') == str(target)
    admin(f'roles/{role_id}', 'PATCH', dict(version=role['role']['version'], name='旧版本'), 409)
    assert len(admin(f'employees/{first}/roles')) == 2
    assert len(admin(f'departments/{target}/managers')) == 2
    for emp in (first, second):
        assert sql(f'SELECT department_id FROM org_employee_department WHERE employee_id={emp} AND is_primary') == str(target)
    assert sql(f'SELECT is_primary FROM org_employee_department WHERE employee_id={fourth} AND department_id={target}') == '0'
    print('PASS: merge, deduplication, name conflicts, stale preview and transaction rollback')

    admin(f'employees/{fourth}/departments', 'PUT', dict(primaryDepartmentId=other, additionalDepartmentIds=[sales]))
    assert preview(target, 'DISABLE')['conflicts'] and preview(target, 'DISABLE', leaf)['conflicts']
    disable = preview(target, 'DISABLE', other)
    assert disable['departmentCount'] == 4 and disable['receiverCount'] == 3
    assert disable['duplicateMemberships'] == 1 and disable['managerCount'] == 3
    sql('''CREATE TRIGGER fail_disable BEFORE UPDATE ON org_department FOR EACH ROW
           SIGNAL SQLSTATE '23000' SET MYSQL_ERRNO=1062, MESSAGE_TEXT='rollback' ''')
    confirm(target, 'DISABLE', other, disable['confirmation'], 409)
    sql('DROP TRIGGER fail_disable')
    assert len(admin(f'employees/{first}/roles')) == 2 and len(admin(f'departments/{target}/managers')) == 2
    assert admin(f'departments/{leaf}')['enabled']
    assert confirm(target, 'DISABLE', other, disable['confirmation']) == target
    assert len(admin('departments?enabled=false')) == 4
    assert len(admin('departments/tree')[0]['children']) == 2
    assert len(admin('departments/tree?includeDisabled=true')[0]['children']) == 3
    assert sql(f'SELECT COUNT(*) FROM org_employee_department WHERE department_id={other} AND is_primary') == '4'
    assert not admin(f'employees/{first}/roles')
    reader('departments', expected=403)
    assert not preview(target, 'DELETE')['confirmation']
    assert preview(other, 'MERGE', target)['conflicts']
    assert preview(other, 'COPY', target)['conflicts']
    admin('departments', 'POST', dict(name='禁用下级', parentId=target), 409)
    admin(f'employees/{first}/departments', 'PUT', dict(primaryDepartmentId=market), 409)
    managers(target, [second], 409)
    admin(f'departments/{market}', 'PUT', dict(name='市场组', parentId=target, enabled=True), 409)
    admin(f'departments/{target}', 'PUT', dict(name='业务二部', parentId=root, enabled=True))
    assert not admin(f'departments/{market}')['enabled']
    assert not admin(f'departments/{target}/managers') and not admin(f'employees/{first}/roles')
    assert sql(f'SELECT COUNT(*) FROM org_employee_department WHERE department_id={target}') == '0'
    assert sql('SELECT COUNT(*) FROM org_department_manager') == '0'
    admin('employees/1/roles', expected=404)
    assert sql("""SELECT COUNT(*) FROM iam_group_member m JOIN iam_permission_group g ON g.id=m.group_id
                  WHERE g.system_key='SUPER_ADMIN' AND m.employee_id=1""") == '1'
    confirm(clone, 'DISABLE')
    assert preview(clone, 'DELETE')['conflicts']
    print('PASS: cascade disable, reception, removal of grants, disabled restrictions and explicit re-enable')


def verify_instances(home, url, password):
    admin = login(url, 'admin', password)
    source = admin('departments', 'POST', dict(name='测试部门'), 201)['id']
    path = f'departments/{source}'
    with server(home, password) as second_url:
        other = login(second_url, 'admin', password)
        pre = admin(path + '/preview', 'POST', dict(operation='COPY'))
        body = dict(confirmation=pre['confirmation'])
        # A second instance can validate the signature, but a different employee cannot reuse it.
        role = admin('roles', 'POST', dict(code='MANAGER', name='维护', permissionCodes=['org.department.manage']), 201)
        employee = sql("SELECT id FROM org_employee WHERE employee_no='E-01'")
        admin(f'employees/{employee}/roles', 'POST', dict(roleId=role['role']['id'], scopeType='COMPANY'), 201)
        staff_password = secrets.token_urlsafe(24)
        admin(f'employees/{employee}/account', 'PUT', dict(loginName='reader', password=staff_password, status='ACTIVE'))
        staff = login(second_url, 'reader', staff_password)
        staff(path + '/copy', 'POST', body, 409)
        staff('departments/' + sql("SELECT id FROM org_department WHERE code='OFFICE'") + '/preview',
              'POST', dict(operation='DISABLE', targetId=source), 403)
        created = other(path + '/copy', 'POST', body, 201)
        assert admin(f'departments/{created}')['name'] == '测试部门（复制）'
        pre = other(path + '/preview', 'POST', dict(operation='COPY'))
        def attempt(api):
            try:
                api(path + '/copy', 'POST', dict(confirmation=pre['confirmation']), 201)
                return 201
            except AssertionError as error:
                return error.args[0][2]
        with ThreadPoolExecutor(2) as pool:
            assert sorted(pool.map(attempt, [admin, other])) == [201, 409]
        assert len(admin('departments?keyword=' + quote('测试部门'))) == 3
        print('PASS: actor binding, management permissions, cross-instance confirmation and concurrent replay')


if __name__ == '__main__':
    password = secrets.token_urlsafe(24)
    ENV['CRM_DEPARTMENT_CONFIRMATION_KEY'] = secrets.token_urlsafe(32)
    with test_database(), tempfile.TemporaryDirectory() as directory, server(Path(directory), password) as url:
        configure_default_password()
        verify(url, password)
        verify_instances(Path(directory), url, password)
