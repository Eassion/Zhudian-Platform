"""Exercise the packaged API against an isolated MySQL database."""
import secrets
import tempfile
from pathlib import Path

from super_admin import ENV, configure_default_password, DEFAULT_PASSWORD, first_login, login, server, sql, test_database

GROUPS = 'permission-groups'
CONTRACTS = 'expense-contracts'


def action(scope, *departments, op='VIEW', obj='expContract3X'):
    return dict(objectCode=obj, actionCode=op, scopeType=scope, departmentIds=list(departments))


def group(name, actions, employees=(), departments=(), roles=()):
    return dict(name=name, enabled=True, actions=actions, members=dict(
        employeeIds=employees, departmentIds=departments, roleIds=roles))


def seed_v5(home, password):
    ENV['SPRING_FLYWAY_TARGET'] = '5'
    with server(home, password):
        sql("""
            INSERT INTO org_department(id,code,name) VALUES (10,'S','待合并'),(11,'T','目标');
            INSERT INTO iam_permission_group(id,name,enabled) VALUES (1,'旧组',1);
            INSERT INTO iam_group_member(group_id,department_id) VALUES (1,10),(1,11);
            INSERT INTO iam_group_action VALUES
              (1,'expContract3X','VIEW','CUSTOM_TREE',10),(1,'expContract3X','VIEW','CUSTOM_TREE',11),
              (1,'expContract3X','EDIT','SELF',NULL),(1,'paymentApp3X','VIEW','COMPANY',NULL);
        """)
    del ENV['SPRING_FLYWAY_TARGET']


def verify(url, password):
    admin = login(url, 'admin', password)
    configure_default_password()
    assert sql("SELECT COUNT(*),COUNT(parent_code) FROM sys_object") == '170\t69'
    assert sql("SELECT success FROM flyway_schema_history WHERE version='6'") == '1'
    legacy = admin(GROUPS + '/1')
    assert legacy['code'] == 'authGroup1' and len(legacy['objectCodes']) == 2
    assert action('CUSTOM_TREE', 10, 11) in legacy['actions']
    assert action('SELF', op='EDIT') in legacy['actions']
    assert action('COMPANY',obj='paymentApp3X') in legacy['actions']
    assert sql("SELECT COUNT(scope_type) FROM iam_group_action WHERE action_code='VIEW'") == '0'
    admin(GROUPS, 'POST', dict(name='非法复制',copyFromGroupId=1), 400)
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
    payment = action('DEPARTMENT_TREE', obj='paymentApp3X')
    payload = group('合同经办', [self_view, edit, payment], [employee, employee])
    for bad in [action('CUSTOM'), action('CUSTOM', other), action(None), action('COMPANY', other), action('SELF', obj='leaseContractDts3X'),
                action('SELF', op='INVALID'), edit]:
        admin(GROUPS, 'POST', dict(payload, actions=[bad]), 400)
    admin(GROUPS, 'POST', dict(payload, actions=[self_view, company]), 400)
    admin(GROUPS, 'POST', group('内置角色', [], roles=[1]), 409)
    admin(GROUPS, 'POST', dict(payload, actions=None), 400)
    admin(GROUPS, 'POST', dict(payload, groupType=2), 400)
    other_role = admin('roles', 'POST', dict(code='BIZ',name='项目角色',roleType='BUSINESS',
                                             businessCode='project3X__bm'), 201)['role']['id']
    admin(GROUPS, 'POST', group('非标准角色', [], roles=[other_role]), 409)
    payload.update(code=admin(GROUPS+'/suggested-code')['code'], description='合同组')
    headers = {}
    created = admin(GROUPS, 'POST', payload, 201, response_headers=headers)
    gid = created['id']
    endpoint = f'{GROUPS}/{gid}'
    assert headers['Location'].endswith(endpoint)
    assert len(created['actions']) == 3 and created['members']['employeeIds'] == [employee]
    assert sql('SELECT COUNT(*) FROM iam_group_action WHERE group_id=2') == '3'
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

    assert created['createdBy'] == created['updatedBy'] == 1 and created['version'] == 1
    assert created['description'] == '合同组'
    admin(GROUPS,'POST',dict(payload,name='编码冲突'),409)
    admin(endpoint,'PUT',dict(payload,code='changed'),400,tag(endpoint))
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
    config = endpoint + '/object-permissions'
    empty = next(o['code'] for o in objects if not o['actions'])
    contract = 'expContract3X'
    permissions = next(o['permissions'] for o in objects if o['code']==contract)
    assert [p['scopeKind'] for p in permissions] == ['VIEW','INDEPENDENT']
    assert all(p['supportBatch'] and len(p['scopeOptions'])==4 for p in permissions)
    staff(config, expected=403)
    data = dict(objectCodes=[contract,empty], actions=[])
    updated = put(data,config)
    assert not updated['actions'] and next(a for a in updated['states'] if a['actionCode']=='EDIT')['locked']
    assert admin(GROUPS+'?keyword='+payload['code'])['items'][0]['objectCount'] == 2
    staff(CONTRACTS,expected=403)
    admin(config,'PUT',dict(data,actions=[edit]),400,tag(config))
    admin(config,'PUT',dict(data,objectCodes=['leaseContractDts3X']),400,tag(config))
    admin(config,'PUT',dict(data,actions=[action('CUSTOM',primary)]),400,tag(config))
    data['actions'] = [self_view, action(None,op='EDIT')]
    updated = put(data,config)
    assert updated == admin(config) and all(a['checked'] and not a['locked'] for a in updated['states'])
    assert staff(CONTRACTS + '/1')['canEdit'] and visible() == {1,3}
    saved = put(dict(name='合同经办',members=payload['members'],enabled=True))
    assert saved['actions'] == updated['actions'] and set(saved['objectCodes']) == set(data['objectCodes'])
    copy = admin(GROUPS, 'POST', dict(name='副本',copyFromGroupId=gid),201)
    assert not copy['enabled'] and not any(copy['members'].values()) and copy['code'] != saved['code']
    assert copy['actions'] == saved['actions'] and copy['objectCodes'] == saved['objectCodes']
    batch = GROUPS + '/object-permissions/batch'
    matrix = GROUPS + '/object-permissions/matrix?objectCode=expContract3X&actionCode=VIEW'
    staff(matrix,expected=403)
    def versions(checked):
        rows = [r for r in admin(matrix)['items'] if r['id'] in (gid,copy['id'])]
        assert len(rows)==2 and all(r['checked']==checked for r in rows)
        return [dict(id=r['id'],version=r['version']) for r in reversed(rows)]
    targets = versions(True)
    request = dict(operation='REVOKE',objectCode=contract,actionCodes=['VIEW'],groups=targets)
    targets[0]['version'] += 1
    admin(batch,'POST',request,412)
    targets[0]['version'] -= 1
    assert versions(True)==targets
    admin(batch,'POST',dict(request,groups=targets*2),400)
    admin(batch,'POST',request,204)
    assert not admin(config)['actions'] and empty in admin(config)['objectCodes']
    assert all(r['locked'] for r in admin(matrix.replace('VIEW','EDIT'))['items'] if r['id'] in (gid,copy['id']))
    assert admin(GROUPS+'/1')['actions']==legacy['actions']
    request.update(operation='GRANT',groups=versions(False),actionCodes=['VIEW','EDIT'])
    admin(batch,'POST',request,400)
    admin(batch,'POST',dict(request,scopeType='SELF'),204)
    assert versions(True)[0]['version']==targets[0]['version']+2
    assert empty in admin(config)['objectCodes']
    admin(batch,'POST',dict(request,groups=versions(True),scopeType='COMPANY'),204)
    assert versions(True)[0]['version']==targets[0]['version']+2 and visible()=={1,3}
    assert staff(CONTRACTS + '/1')['canEdit']
    sql("UPDATE sys_object_action SET support_batch=0,enabled=0 WHERE action_code='EDIT'")
    assert not staff(CONTRACTS + '/1')['canEdit']
    admin(batch,'POST',dict(request,groups=versions(True)),400)
    sql("UPDATE sys_object_action SET support_batch=1,enabled=1 WHERE action_code='EDIT'")
    print('PASS: migration, empty objects, inherited scope, copy, matrix and atomic batch changes')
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
    for rule, expected in [(action('DEPARTMENT'), {1}), (action('DEPARTMENT_TREE'), {1,2})]:
        put(dict(reader, actions=[rule]), read_path)
        assert visible() == expected
    admin(read_path, 'DELETE', expected=204, headers=tag(read_path))
    staff(CONTRACTS, expected=403)
    print('PASS: standard scopes, pagination, same-group editing, read-only records and child access')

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

    source, target = 10, 11
    endpoint = GROUPS+'/1'
    put(group('部门合并', [action('CUSTOM_TREE',source,target), edit], departments=[source,target]),endpoint)
    detail = admin(endpoint)
    sql(f"INSERT INTO crm_expense_contract(id,name,owner_id,dept_id,is_read_only) VALUES(5,'E',{employee},10,0),(6,'F',1,11,0)")
    put(dict(name=detail['name'],members=dict(detail['members'],employeeIds=[employee])),endpoint)
    assert visible()=={5,6} and staff(CONTRACTS+'/5')['canEdit'] and not staff(CONTRACTS+'/6')['canEdit']
    sql("DELETE FROM crm_expense_contract WHERE id IN (5,6)")
    put(dict(name=detail['name'],members=detail['members']),endpoint)
    staff(CONTRACTS,expected=403)
    previous = tag(endpoint)
    staff(path + '/departments', 'PUT', dict(primaryDepartmentId=source), 403)
    route = f'departments/{source}'
    assert admin(route+'/preview', 'POST', dict(operation='DELETE'))['conflicts']
    merge = dict(operation='MERGE',targetId=target)
    staff(route+'/preview', 'POST', merge, 403)
    impact = admin(route+'/preview', 'POST', merge)
    assert impact['groupMemberCount'] == impact['groupScopeCount'] == 1
    admin(route+'/merge', 'POST', dict(targetId=target,confirmation=impact['confirmation']))
    detail = admin(endpoint)
    assert tag(endpoint) != previous
    assert detail['members']['departmentIds'] == [target]
    assert next(a for a in detail['actions'] if a['actionCode']=='VIEW')['departmentIds']==[target]
    route = f'departments/{target}'
    impact = admin(route+'/preview', 'POST', dict(operation='DISABLE'))
    admin(route+'/disable', 'POST', dict(confirmation=impact['confirmation']))
    detail = admin(endpoint)
    assert not detail['members']['departmentIds'] and not detail['actions']
    print('PASS: department impact, assignment guards, deduplication and revocation')


def check_conflicts(home):
    secret = secrets.token_urlsafe(24)
    seed_v5(home, secret)
    sql("""INSERT INTO iam_role(id,code,name,role_type) VALUES (20,'BIZ','业务',2),(21,'UNKNOWN','未知',88);
           INSERT INTO iam_group_member(group_id,role_id) VALUES (1,20),(1,21);""")
    try:
        with server(home, secret):
            raise AssertionError('unexpected V6 migration')
    except AssertionError as exc:
        assert 'role 1/20' in str(exc) and 'role 1/21' in str(exc), exc
    assert not sql("SHOW TABLES LIKE 'sys_object_action'")
    assert sql("SELECT role_type FROM iam_role WHERE id=20") == '2'
    print('PASS: conflicting roles reported before schema changes')


if __name__ == '__main__':
    with test_database(), tempfile.TemporaryDirectory() as home:
        check_conflicts(Path(home))
    with test_database(), tempfile.TemporaryDirectory() as home:
        secret = secrets.token_urlsafe(24)
        seed_v5(Path(home), secret)
        with server(Path(home), secret) as base:
            verify(base, secret)
