"""Exercise the packaged API against an isolated MySQL database."""
import secrets
import tempfile
from pathlib import Path

from super_admin import configure_default_password, DEFAULT_PASSWORD, first_login, login, server, sql, test_database

GROUPS = 'permission-groups'
CONTRACTS = 'expense-contracts'


def action(scope, *departments, op='VIEW', obj='expContract3X'):
    return dict(objectCode=obj, actionCode=op, scopeType=scope, departmentIds=list(departments))


def group(name, actions, employees=(), departments=(), roles=()):
    return dict(name=name, enabled=True, actions=actions, members=dict(
        employeeIds=employees, departmentIds=departments, roleIds=roles))


def verify(url, password):
    admin = login(url, 'admin', password)
    configure_default_password()
    assert sql("SELECT COUNT(*),COUNT(parent_code) FROM sys_object") == '170\t69'
    objects = admin(GROUPS + '/objects')
    assert len(objects) == 101 and 'leaseContractDts3X' not in {o['code'] for o in objects}
    assert next(o for o in objects if o['code'] == 'expContract3X')['actions'] == ['VIEW', 'EDIT']

    def dept(name, parent=None):
        return admin('departments', 'POST', dict(name=name, parentId=parent), 201)['id']

    primary, other = dept('工程部'), dept('运维部')
    child = dept('工程一部', primary)
    employee = admin('employees', 'POST', dict(name='甲', employmentStatus='ACTIVE',
        primaryDepartmentId=primary, additionalDepartmentIds=[other]), 201)['employee']['id']
    path = f'employees/{employee}'
    admin(path + '/account', 'PUT', dict(loginName='staff', status='ACTIVE'))
    staff = login(url, 'staff', first_login(url, 'staff', DEFAULT_PASSWORD))
    staff(GROUPS, expected=403)
    staff(CONTRACTS, expected=403)
    sql(f"""INSERT INTO crm_expense_contract(id,name,owner_id,dept_id,is_read_only)
            VALUES(1,'A',{employee},{primary},0),(2,'B',1,{child},0),(3,'C',{employee},{other},0),
                  (4,'D',1,NULL,1);
            INSERT INTO crm_lease_contract_line(id,master_id) VALUES(1,2);
            INSERT INTO crm_payment_request(name,dept_id) VALUES('P',{primary}),('Q',{other}),('R',{child});""")
    company = action('COMPANY')
    self_view, edit = action('SELF'), action('SELF', op='EDIT')
    custom = action('CUSTOM', primary, other, primary, obj='paymentApp3X')
    payload = group('合同经办', [self_view, edit, custom], [employee, employee])
    for bad in [action('CUSTOM'), action('COMPANY', other), action('SELF', obj='leaseContractDts3X'),
                action('SELF', op='INVALID'), edit]:
        admin(GROUPS, 'POST', dict(payload, actions=[bad]), 400)
    admin(GROUPS, 'POST', dict(payload, actions=[self_view, company]), 400)
    admin(GROUPS, 'POST', group('内置角色', [], roles=[1]), 409)
    admin(GROUPS, 'POST', dict(payload, actions=None), 400)
    headers = {}
    created = admin(GROUPS, 'POST', payload, 201, response_headers=headers)
    gid = created['id']
    endpoint = f'{GROUPS}/{gid}'
    assert headers['Location'].endswith(endpoint)
    assert len(created['actions']) == 3 and created['members']['employeeIds'] == [employee]
    assert sql('SELECT COUNT(*) FROM iam_group_action') == '4'
    assert staff('payment-requests')['total'] == 2
    admin(GROUPS, 'POST', payload, 409)
    summary = admin(GROUPS+'?enabled=true&size=1')['items'][0]
    assert (summary['memberCount'], summary['objectCount']) == (1, 2)

    def tag(route):
        h = {}
        admin(route, response_headers=h)
        return {'If-Match': h['ETag']}

    def put(body, route=endpoint):
        return admin(route, 'PUT', body, headers=tag(route))

    stale = tag(endpoint)
    assert stale['If-Match'] == headers['ETag']
    admin(endpoint, 'PUT', payload, 428)
    put(dict(payload, actions=[self_view, edit]))
    admin(endpoint, 'PUT', payload, 412, stale)
    admin(endpoint, 'DELETE', expected=412, headers=stale)
    staff('payment-requests', expected=403)
    print('PASS: catalog, validation, round trip, ETags and action replacement')

    def visible():
        return {x['id'] for x in staff(CONTRACTS)['items']}

    assert visible() == {1, 3}
    staff(CONTRACTS + '/lease-lines/1', expected=404)
    reader = group('合同查阅', [company], departments=[other])
    read_path = GROUPS + '/' + str(admin(GROUPS, 'POST', reader, 201)['id'])
    assert visible() == {1, 2, 3, 4}
    assert staff(CONTRACTS + '/lease-lines/1')['masterId'] == 2
    assert staff(CONTRACTS+'?size=1')['total'] == 4
    # 本组查看仍为仅本人，不能借另一个组的全企业查看扩大编辑范围。
    put(dict(payload, actions=[self_view, action('COMPANY', op='EDIT')]))
    assert staff(CONTRACTS + '/1')['canEdit']
    assert not staff(CONTRACTS + '/2')['canEdit']
    staff(CONTRACTS + '/2', 'PUT', dict(name='bad'), 403)
    staff(CONTRACTS + '/batch', 'PUT', dict(changes=[dict(id=1,name='bad'),dict(id=2,name='bad')]), 403)
    assert staff(CONTRACTS + '/1')['name'] == 'A'
    staff(CONTRACTS + '/batch', 'PUT', dict(changes=[dict(id=1,name='A1'),dict(id=3,name='C1')]), 204)
    assert staff(CONTRACTS + '/3')['name'] == 'C1'
    for _ in range(2):
        assert staff(CONTRACTS + '/1', 'PUT', dict(name='changed'))['name'] == 'changed'
    admin(CONTRACTS + '/4', 'PUT', dict(name='bad'), 409)
    put(dict(payload, enabled=False))
    staff(CONTRACTS + '/1', 'PUT', dict(name='bad'), 403)
    for rule, expected in [(action('DEPARTMENT'), {1}), (action('DEPARTMENT_TREE'), {1,2}),
                           (action('CUSTOM',other), {3}), (action('CUSTOM_TREE',primary), {1,2})]:
        put(dict(reader, actions=[rule]), read_path)
        assert visible() == expected
    admin(read_path, 'DELETE', expected=204, headers=tag(read_path))
    staff(CONTRACTS, expected=403)
    print('PASS: six scopes, pagination, same-group editing, read-only records and child access')

    def role(code, permissions):
        body = dict(code=code, name=code, permissionCodes=permissions)
        return admin('roles', 'POST', body, 201)['role']['id']

    manager = role('MANAGER', ['org.role.assign', 'org.employee.manage', 'org.department.manage'])
    admin(path + '/roles', 'POST', dict(roleId=manager, scopeType='COMPANY'), 201)
    moving = dept('调整部门')
    put(group('部门树', [action('DEPARTMENT_TREE')], [employee]))
    staff(f'departments/{moving}', 'PUT', dict(name='调整部门', parentId=primary), 403)
    staff(f'departments/{moving}', 'PUT', dict(name='调整部门', parentId=other))
    staff(path + '/departments', 'PUT', dict(primaryDepartmentId=other), 403)
    viewer = role('READER', [])
    put(group('受限角色', [company, edit], roles=[viewer]))
    grant = dict(roleId=viewer, departmentId=primary, scopeType='DEPARTMENT')
    staff(path + '/roles', 'POST', grant, 403)
    staff('employees/batch/roles', 'PUT', dict(employeeIds=[employee], roleGrants=[grant]), 403)
    gid = admin(path + '/roles', 'POST', grant, 201)['id']
    assert visible() == {1}
    admin(path + f'/roles/{gid}', 'DELETE', expected=204)
    admin(path + '/roles', 'POST', dict(grant, scopeType='DEPARTMENT_TREE'), 201)
    assert visible() == {1,2}
    staff(CONTRACTS + '/2', 'PUT', dict(name='bad'), 403)
    staff(CONTRACTS + '/3', 'PUT', dict(name='bad'), 404)
    admin(f'roles/{viewer}', 'PUT', dict(name='READER', code='READER', enabled=False, permissionCodes=[]))
    staff(CONTRACTS, expected=403)
    assert not admin(endpoint)['references'][0]['active']
    put(group('保留停用角色', [company], roles=[viewer]))
    print('PASS: role limits, disabled references and indirect delegation checks')

    source, target = dept('待合并'), dept('目标')
    put(group('部门合并', [action('CUSTOM',source,target), edit], departments=[source,target]))
    staff(path + '/departments', 'PUT', dict(primaryDepartmentId=source), 403)
    route = f'departments/{source}'
    assert admin(route+'/preview', 'POST', dict(operation='DELETE'))['conflicts']
    merge = dict(operation='MERGE',targetId=target)
    staff(route+'/preview', 'POST', merge, 403)
    impact = admin(route+'/preview', 'POST', merge)
    assert impact['groupMemberCount'] == impact['groupScopeCount'] == 1
    admin(route+'/merge', 'POST', dict(targetId=target,confirmation=impact['confirmation']))
    detail = admin(endpoint)
    assert detail['members']['departmentIds'] == [target]
    assert next(a for a in detail['actions'] if a['actionCode']=='VIEW')['departmentIds']==[target]
    route = f'departments/{target}'
    impact = admin(route+'/preview', 'POST', dict(operation='DISABLE'))
    admin(route+'/disable', 'POST', dict(confirmation=impact['confirmation']))
    detail = admin(endpoint)
    assert not detail['members']['departmentIds'] and not detail['actions']
    print('PASS: department impact, assignment guards, deduplication and revocation')


if __name__ == '__main__':
    with test_database(), tempfile.TemporaryDirectory() as home:
        secret = secrets.token_urlsafe(24)
        with server(Path(home), secret) as base:
            verify(base, secret)
