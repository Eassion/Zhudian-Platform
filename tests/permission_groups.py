"""Exercise the packaged API against an isolated MySQL database."""
import secrets
import subprocess
import tempfile
from pathlib import Path

from super_admin import (DB, ENV, MYSQL, ROOT, configure_default_password, DEFAULT_PASSWORD,
                         first_login, login, server, sql, test_database)

GROUPS = 'permission-groups'
CONTRACTS = 'expense-contracts'


def action(scope, *departments, op='VIEW', obj='expContract3X'):
    return dict(objectCode=obj, actionCode=op, scopeType=scope, departmentIds=list(departments))


def group(name, actions, employees=(), departments=(), roles=()):
    return dict(name=name, enabled=True, actions=actions, objectCodes=sorted({a['objectCode'] for a in actions}), members=dict(
        employeeIds=employees, departmentIds=departments, roleIds=roles))


def check_catalog_files():
    db = Path(__file__).resolve().parents[1] / 'src/main/resources/db'
    def rows(name):
        return [line.split('\t') for line in (db / name).read_text(encoding='utf-8').splitlines()]

    catalog = rows('actions-v9.tsv')
    buttons = rows('buttons-v9.tsv')
    keys = {(code, op) for code, op, _, _ in catalog}
    assert len(keys)==len(catalog)==1805
    assert len({(row[0],row[1]) for row in buttons})==len(buttons)==1863
    assert sum(len(groups.split(',')) for _,_,_,groups in catalog if groups!='-')==4356
    assert sum(op=='VIEW' for _,op in keys)==101
    assert sum(api in ('draftBox','draftSave') for _,api,*_ in buttons)==188
    for code, api, _, _, _, owner, op in buttons:
        if api in ('draftBox','draftSave'):
            assert op=='-'
        else:
            assert (owner,op) in keys
        if code!=owner:
            assert api=='btnStopPay' and op=='STOP_PAY' and owner in ('otherPayment3X','centralizedPayApp3X')
    print('PASS: action keys, template grants and button mappings')


def seed_v5():
    # Restore the old schema before starting the new application, which requires V13.
    for i in range(1,6):
        with next((ROOT/'src/main/resources/db/migration').glob(f'V{i}__*.sql')).open('rb') as schema:
            subprocess.run(MYSQL+[DB],env=ENV,stdin=schema,check=True)
    ENV.update(SPRING_FLYWAY_BASELINE_ON_MIGRATE='true', SPRING_FLYWAY_BASELINE_VERSION='5')
    sql("""
            INSERT INTO org_department(id,code,name) VALUES (10,'S','待合并'),(11,'T','目标');
            INSERT INTO iam_permission_group(id,name,enabled) VALUES (1,'旧组',1);
            INSERT INTO iam_group_member(group_id,department_id) VALUES (1,10),(1,11);
            INSERT INTO iam_group_action VALUES
              (1,'expContract3X','VIEW','CUSTOM_TREE',10),(1,'expContract3X','VIEW','CUSTOM_TREE',11),
              (1,'expContract3X','EDIT','SELF',NULL),(1,'paymentApp3X','VIEW','COMPANY',NULL);
        """)



def verify(url, password):
    call = login(url, 'admin', password)
    response = {}
    objects = call(GROUPS+'/objects', response_headers=response)
    header = 'X-Object-Catalog-Version'
    revision = response[header]

    def admin(path, method='GET', body=None, expected=200, headers=None, response_headers=None):
        return call(path, method, body, expected, {header: revision, **(headers or {})}, response_headers)

    def tag(route):
        h = {}
        admin(route, response_headers=h)
        return {'If-Match': h['ETag']}

    template = set()
    for line in (ROOT / 'src/main/resources/db/actions-v9.tsv').read_text(encoding='utf-8').splitlines():
        obj, op, _, grants = line.split('\t')
        if grants != '-':
            for pair in grants.split(','):
                key, scope = pair.split('=')
                template.add((key, obj, op, scope, '0' if op == 'VIEW' else '1'))
    actual = sql("""SELECT g.system_key,a.object_code,a.action_code,
                    IF(a.action_code='VIEW',o.scope_type,COALESCE(a.scope_type,'FOLLOW')),a.display_only
                    FROM iam_group_action a JOIN iam_permission_group g ON g.id=a.group_id
                    JOIN iam_group_object o ON o.group_id=a.group_id AND o.object_code=a.object_code
                    WHERE g.system_key IS NOT NULL""").splitlines()
    assert len(actual) == 4356 and {tuple(line.split('\t')) for line in actual} == template
    assert sum(len(o['permissions']) for o in objects)==1805
    assert sum(len(o['actions']) for o in objects)==1805
    assert sum(len(p['buttons']) for o in objects for p in o['permissions'])==1675
    presets = [g for g in admin(GROUPS)['items'] if g['systemKey']]
    assert [g['objectCount'] for g in presets]==[94,94,38,21,94,101]
    assert all(not g['enabled'] and not g['memberCount'] for g in presets[:5])
    for g in presets:
        route = GROUPS+'/'+str(g['id'])
        admin(route,'DELETE',expected=409,headers=tag(route))
        admin(route,'PUT',dict(name='改名'),409,tag(route))
    managed = admin(route)
    assert not managed['deletable'] and not managed['copyable']
    assert managed['managed'] and managed['members']['employeeIds']==[1] and len(managed['actions'])==1805
    admin(GROUPS, 'POST', dict(name='超管副本',copyFromGroupId=g['id']),409,tag(route))
    assert sql("SELECT COUNT(*) FROM iam_group_action a JOIN iam_permission_group g ON g.id=a.group_id "
               "WHERE g.system_key IS NOT NULL AND action_code<>'VIEW' AND display_only")=='4015'
    assert sql("SELECT COUNT(*) FROM iam_group_action WHERE group_id=1 AND action_code IN ('LIST','DETAIL')")=='3'
    call(GROUPS,'POST',group('缺少版本',[]),428)
    call(GROUPS,'POST',group('错误版本',[]),412,{header:'old'})
    admin(GROUPS,'POST',dict(name='缺少对象',actions=[]),400)
    settings = 'objects/expContract3X/settings'
    edit_button = 'objects/expContract3X/buttons/edit/permissions'
    child_settings = 'objects/otherPaymentDts3X/settings'
    child_button = 'objects/otherPaymentDts3X/buttons/btnStopPay/permissions'
    assert all(row['locked'] for row in admin(child_settings)['groups'])
    assert admin(child_button)['actionCode']=='STOP_PAY' and admin(child_button)['inherited']
    assert len(admin('objects/expContract3X/buttons'))==26
    assert len(admin('objects/expContract3X/buttons/delete/permissions')['buttons'])==2
    admin(child_button,'PATCH',dict(groupChanges=[]),400,tag(child_button))
    admin(child_settings,'PATCH',dict(groupChanges=[]),400,tag(child_settings))
    icon = dict(icon='solar:clipboard-text-bold-duotone',iconColor='#13BF83')
    parent = 'objects/' + admin(child_settings)['permissionObjectCode'] + '/settings'
    previous = admin(parent)
    icons = """
        buildings filter magnifier user-rounded palette case structure file-text file-user target
        ruler-cross-pen folder-tree user-id layers box shield-check users-group-rounded
        buildings-2 signpost-2 crown house city toolbox settings sledgehammer ruler-angular
        users-group-two-rounded streets-map-point delivery garage paint-roller container archive-down archive-up
        card card-receive card-send bill-check bill-list bill hand-money wallet-money wad-of-money safe-square calculator
        pie-chart-2 database presentation-graph chart-square graph-new-up file-chart file-spreadsheet file-search chart-2
        clipboard-text clipboard-check calendar-date folder-open file-pen chat-round-dots flag-2 map-point-wave bell-bing
    """.split()
    assert len(icons) == len(set(icons)) == 63
    colors = ('#FF4D4F', '#1890FF', '#13BF83', '#FF9138', '#745BF7')
    legacy = dict(icon='solar:folder-bold-duotone', iconColor='#1890FF')
    admin(child_settings, 'PATCH', legacy, 400, tag(child_settings))
    sql("""UPDATE sys_object SET icon='solar:folder-bold-duotone',icon_color='#13BF83'
           WHERE code='otherPaymentDts3X'""")
    admin(child_settings, 'PATCH', legacy, headers=tag(child_settings))
    saved = admin(child_settings)
    assert saved['icon'] == legacy['icon'] and saved['iconColor'] == legacy['iconColor']
    for i, name in enumerate(icons):
        code, color = f'solar:{name}-bold-duotone', colors[i % len(colors)]
        admin(child_settings, 'PATCH', dict(icon=code, iconColor=color), headers=tag(child_settings))
        saved = admin(child_settings)
        assert (saved['icon'], saved['iconColor']) == (code, color), code
    assert admin('objects/otherPaymentDts3X')['icon'] == saved['icon']
    assert all(admin(parent)[key] == previous[key] for key in ('icon', 'iconColor'))
    admin(child_settings, 'PATCH', legacy, 400, tag(child_settings))
    admin(child_settings,'PATCH',dict(icon, iconColor='#3370FF'),400,tag(child_settings))
    print('PASS: 63 Solar icons, five colors, legacy retention and parent isolation')
    admin(child_settings,'PATCH',dict(icon=None,iconColor=None),headers=tag(child_settings))
    assert admin(child_settings)['icon'] is None
    admin(settings,'PATCH',icon,428)
    admin(settings,'PATCH',dict(icon='https://invalid',iconColor='#13BF83'),400,tag(settings))
    admin(settings,'PATCH',dict(iconColor='#13BF83'),400,tag(settings))
    admin(settings,'PATCH',dict(actions=[]),400,tag(settings))
    probe = admin(GROUPS,'POST',group('联动校验',[]),201)
    probe_path = GROUPS+'/'+str(probe['id'])
    def delta(allowed, **extra):
        return dict(id=probe['id'],version=admin(probe_path)['version'],allowed=allowed,**extra)
    previous = tag(settings)
    grant = delta(True,scopeType='SELF')
    admin(settings,'PATCH',dict(icon,groupChanges=[grant,dict(grant,id=g['id'],version=g.get('version',1))]),409,previous)
    assert not admin(probe_path)['actions'] and admin(settings)['icon'] is None
    admin(settings,'PATCH',dict(icon,groupChanges=[grant]),headers=previous)
    assert admin(probe_path)['actions']==[action('SELF')]
    admin(settings,'PATCH',icon,412,previous)
    old_button = tag(edit_button)
    admin(edit_button,'PATCH',dict(groupChanges=[delta(True)]),headers=old_button)
    assert action(None,op='EDIT') in admin(probe_path)['actions']
    admin(edit_button,'PATCH',dict(groupChanges=[delta(False)]),412,old_button)
    admin(settings,'PATCH',dict(groupChanges=[delta(False)]),headers=tag(settings))
    assert not admin(probe_path)['actions'] and admin(probe_path)['objectCodes']==['expContract3X']
    admin(probe_path,'DELETE',expected=204,headers=tag(probe_path))
    print('PASS: object settings, buttons, inherited and atomic changes')
    print('PASS: protected presets, catalog, version enforcement and legacy backfill')
    configure_default_password()
    assert sql("SELECT COUNT(*),COUNT(parent_code) FROM sys_object") == '170\t69'
    assert sql("SELECT success FROM flyway_schema_history WHERE version='6'") == '1'
    legacy = admin(GROUPS + '/1')
    assert legacy['code'] == 'authGroup1' and len(legacy['objectCodes']) == 2
    assert action('CUSTOM_TREE', 10, 11) in legacy['actions']
    assert action('SELF', op='EDIT') in legacy['actions']
    assert action('COMPANY',obj='paymentApp3X') in legacy['actions']
    assert sql("SELECT COUNT(scope_type) FROM iam_group_action WHERE action_code='VIEW'") == '0'
    admin(GROUPS, 'POST', dict(name='非法复制',copyFromGroupId=1), 400, tag(GROUPS+'/1'))
    objects = admin(GROUPS + '/objects')
    assert len(objects) == 101 and 'leaseContractDts3X' not in {o['code'] for o in objects}
    assert next(o for o in objects if o['code'] == 'expContract3X')['actions'][:4] == ['VIEW', 'EDIT', 'LIST', 'DETAIL']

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
    listing, detail_op = action(None,op='LIST'), action(None,op='DETAIL')
    reads = [listing,detail_op]
    payload = group('合同经办', [self_view, edit, payment, *reads, action(None,op='LIST',obj='paymentApp3X')], [employee, employee])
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
    assert len(created['actions']) == 6 and created['members']['employeeIds'] == [employee]
    assert sql(f'SELECT COUNT(*) FROM iam_group_action WHERE group_id={gid}') == '6'
    def legacy_grants(group_id=gid):
        # Only test fixtures can simulate pre-upgrade executable rows.
        sql(f'UPDATE iam_group_action SET display_only=0 WHERE group_id={group_id}')

    staff('payment-requests',expected=403)
    staff(CONTRACTS+'/1','PUT',dict(name='denied'),403)
    assert sql(f'SELECT SUM(display_only) FROM iam_group_action WHERE group_id={gid}')=='6'
    legacy_grants()
    assert staff('payment-requests')['total'] == 2
    admin(GROUPS, 'POST', payload, 409)
    summary = admin(GROUPS+'?enabled=true&size=1')['items'][0]
    assert (summary['memberCount'], summary['objectCount']) == (1, 2)

    def put(body, route=endpoint):
        return admin(route, 'PUT', body, headers=tag(route))

    assert created['createdBy'] == created['updatedBy'] == 1 and created['version'] == 1
    assert created['description'] == '合同组'
    admin(GROUPS,'POST',dict(payload,name='编码冲突'),409)
    admin(endpoint,'PUT',dict(payload,code='changed'),400,tag(endpoint))
    stale = tag(endpoint)
    assert stale['If-Match'] == headers['ETag']
    admin(endpoint, 'PUT', payload, 428)
    put(dict(payload, actions=[self_view, edit, *reads]))
    admin(endpoint, 'PUT', payload, 412, stale)
    admin(endpoint, 'DELETE', expected=412, headers=stale)
    staff('payment-requests', expected=403)
    print('PASS: catalog, validation, round trip, ETags and action replacement')

    def visible():
        return {x['id'] for x in staff(CONTRACTS)['items']}

    assert visible() == {1, 3}
    config = endpoint + '/object-permissions'
    empty = next(o['code'] for o in objects if o['code']=='customer')
    contract = 'expContract3X'
    permissions = next(o['permissions'] for o in objects if o['code']==contract)
    assert len(permissions)==25
    permissions = [p for p in permissions if p['enabled'] and p['supportBatch']]
    assert [p['scopeKind'] for p in permissions]==['VIEW']+['INDEPENDENT']*3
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
    data['actions'] = [self_view]
    put(data,config)
    staff(CONTRACTS,expected=403)
    staff(CONTRACTS+'/1',expected=403)
    workbench = 'workbench/objects/expContract3X/buttons'
    assert staff(workbench)==dict(visibleButtonApis=['draftBox'],draftSaveScenes=[])
    staff('workbench/objects/unknown/buttons',expected=404)
    put(dict(data,actions=[action(None,op='CREATE')]),config)
    assert staff(workbench)['draftSaveScenes']==['CREATE']
    put(dict(data,actions=[self_view,edit,action(None,op='EXPORT'),action(None,op='PRINT')]),config)
    result=staff(workbench)
    assert result['draftSaveScenes']==['EDIT']
    assert {'export','batchExport','print','edit'} <= set(result['visibleButtonApis'])
    assert 'batchPrint' not in result['visibleButtonApis']
    staff(CONTRACTS+'/1','PUT',dict(name='denied'),403)
    sql("UPDATE sys_object_action SET config_enabled=0 WHERE object_code='expContract3X' AND action_code='EXPORT'")
    assert {'export','batchExport'}.isdisjoint(staff(workbench)['visibleButtonApis'])
    sql("UPDATE sys_object_action SET config_enabled=1 WHERE object_code='expContract3X' AND action_code='EXPORT'")
    second = group('部门导出', [company, action(None,op='EXPORT')], departments=[other])
    second_path = GROUPS+'/'+str(admin(GROUPS,'POST',second,201)['id'])
    put(data,config)
    assert {'export','batchExport'} <= set(staff(workbench)['visibleButtonApis'])
    # Invalid legacy data cannot borrow VIEW from the employee's other group.
    sql(f"DELETE FROM iam_group_action WHERE group_id={second_path.split('/')[-1]} AND action_code='VIEW'")
    assert {'export','batchExport'}.isdisjoint(staff(workbench)['visibleButtonApis'])
    admin(second_path,'DELETE',expected=204,headers=tag(second_path))
    payment_code='otherPayment3X'
    put(dict(objectCodes=[payment_code],actions=[action('SELF',obj=payment_code),action(None,op='STOP_PAY',obj=payment_code)]),config)
    assert staff('workbench/objects/otherPaymentDts3X/buttons')['visibleButtonApis']==['btnStopPay']
    assert {'export','batchExport'}.isdisjoint(staff(workbench)['visibleButtonApis'])
    put(dict(data,actions=[self_view,edit]),config)
    legacy_grants()
    staff(CONTRACTS+'/1','PUT',dict(name='A'),204)
    staff(CONTRACTS+'/1',expected=403)
    put(dict(data,actions=[self_view,detail_op]),config)
    legacy_grants()
    staff(CONTRACTS,expected=403)
    assert not staff(CONTRACTS+'/1')['canEdit']
    put(dict(data,actions=[self_view,listing]),config)
    legacy_grants()
    staff(CONTRACTS+'/1',expected=403)
    assert visible()=={1,3}
    data['actions'] = [self_view, action(None,op='EDIT'), *reads]
    updated = put(data,config)
    legacy_grants()
    assert updated == admin(config) and sum(a['checked'] and not a['locked'] for a in updated['states'])==4
    assert staff(CONTRACTS + '/1')['canEdit'] and visible() == {1,3}
    saved = put(dict(name='合同经办',members=payload['members'],enabled=True))
    assert saved['actions'] == updated['actions'] and set(saved['objectCodes']) == set(data['objectCodes'])
    copy = admin(GROUPS, 'POST', dict(name='副本',copyFromGroupId=gid),201,tag(endpoint))
    assert not copy['enabled'] and not any(copy['members'].values()) and copy['code'] != saved['code']
    assert sql(f"SELECT MIN(display_only) FROM iam_group_action WHERE group_id={copy['id']}")=='1'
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
    request.update(operation='GRANT',groups=versions(False),actionCodes=['VIEW','EDIT','LIST','DETAIL'])
    admin(batch,'POST',request,400)
    admin(batch,'POST',dict(request,scopeType='SELF'),204)
    assert versions(True)[0]['version']==targets[0]['version']+2
    assert empty in admin(config)['objectCodes']
    admin(batch,'POST',dict(request,groups=versions(True),scopeType='COMPANY'),204)
    staff(CONTRACTS,expected=403)
    legacy_grants()
    assert versions(True)[0]['version']==targets[0]['version']+2 and visible()=={1,3}
    assert staff(CONTRACTS + '/1')['canEdit']
    sql("UPDATE sys_object_action SET support_batch=0,enabled=0 WHERE action_code='EDIT' AND object_code='expContract3X'")
    assert not staff(CONTRACTS + '/1')['canEdit']
    assert 'edit' in staff(workbench)['visibleButtonApis']
    admin(CONTRACTS + '/1','PUT',dict(name='bad'),403)
    admin(batch,'POST',dict(request,groups=versions(True)),412)
    sql("UPDATE sys_object_action SET support_batch=1,enabled=1 WHERE action_code='EDIT' AND object_code='expContract3X'")
    print('PASS: migration, empty objects, inherited scope, copy, matrix and atomic batch changes')
    staff(CONTRACTS + '/lease-lines/1', expected=404)
    reader = group('合同查阅', [company,*reads], departments=[other])
    read_path = GROUPS + '/' + str(admin(GROUPS, 'POST', reader, 201)['id'])
    legacy_grants(int(read_path.split('/')[-1]))
    assert visible() == {1, 2, 3, 4}
    assert staff(CONTRACTS + '/lease-lines/1')['masterId'] == 2
    assert staff(CONTRACTS+'?size=1')['total'] == 4
    # 本组查看仍为仅本人，不能借另一个组的全企业查看扩大编辑范围。
    put(dict(payload, actions=[self_view, action('COMPANY', op='EDIT')]))
    assert staff(CONTRACTS + '/1')['canEdit']
    assert not staff(CONTRACTS + '/2')['canEdit']
    staff(CONTRACTS + '/2', 'PUT', dict(name='bad'), 404)
    staff(CONTRACTS + '/batch', 'PUT', dict(changes=[dict(id=1,name='bad'),dict(id=2,name='bad')]), 404)
    assert staff(CONTRACTS + '/1')['name'] == 'A'
    staff(CONTRACTS + '/batch', 'PUT', dict(changes=[dict(id=1,name='A1'),dict(id=3,name='C1')]), 204)
    assert staff(CONTRACTS + '/3')['name'] == 'C1'
    for _ in range(2):
        staff(CONTRACTS + '/1', 'PUT', dict(name='changed'),204)
        assert staff(CONTRACTS + '/1')['name']=='changed'
    admin(CONTRACTS + '/4', 'PUT', dict(name='bad'), 409)
    put(dict(payload, enabled=False))
    staff(CONTRACTS + '/1', 'PUT', dict(name='bad'), 403)
    for rule, expected in [(action('DEPARTMENT'), {1}), (action('DEPARTMENT_TREE'), {1,2})]:
        put(dict(reader, actions=[rule,*reads]), read_path)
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
    put(group('受限角色', [company, edit,*reads], roles=[viewer]))
    legacy_grants()
    grant = dict(roleId=viewer, departmentId=primary, scopeType='DEPARTMENT')
    staff(path + '/roles', 'POST', grant, 403)
    staff('employees/batch/roles', 'PUT', dict(employeeIds=[employee], roleGrants=[grant]), 403)
    gid = admin(path + '/roles', 'POST', grant, 201)['id']
    assert visible() == {1}
    admin(path + f'/roles/{gid}', 'DELETE', expected=204)
    admin(path + '/roles', 'POST', dict(grant, scopeType='DEPARTMENT_TREE'), 201)
    assert visible() == {1,2}
    staff(CONTRACTS + '/2', 'PUT', dict(name='bad'), 404)
    staff(CONTRACTS + '/3', 'PUT', dict(name='bad'), 404)
    admin(f'roles/{viewer}', 'PUT', dict(name='READER', code='READER', enabled=False, permissionCodes=[]))
    staff(CONTRACTS, expected=403)
    assert not admin(endpoint)['references'][0]['active']
    put(group('保留停用角色', [company], roles=[viewer]))
    print('PASS: role limits, disabled references and indirect delegation checks')

    source, target = 10, 11
    endpoint = GROUPS+'/1'
    put(group('部门合并', [action('CUSTOM_TREE',source,target), edit,*reads], departments=[source,target]),endpoint)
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
    seed_v5()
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
    check_catalog_files()
    with test_database(), tempfile.TemporaryDirectory() as home:
        check_conflicts(Path(home))
    with test_database(), tempfile.TemporaryDirectory() as home:
        secret = secrets.token_urlsafe(24)
        seed_v5()
        with server(Path(home), secret) as base:
            verify(base, secret)
