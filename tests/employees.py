"""Employee API acceptance tests. Disposable MySQL schema and loopback-only invitation sink."""
import json
import secrets
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from http.cookiejar import CookieJar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread
from urllib.request import build_opener, HTTPCookieProcessor, ProxyHandler

from super_admin import ENV, first_login, login, request, server, sql, test_database


class Gateway(BaseHTTPRequestHandler):
    messages = []
    fail = False

    def do_POST(self):
        self.messages.append(json.loads(self.rfile.read(int(self.headers['Content-Length']))))
        self.send_response(503 if self.fail else 204)
        self.end_headers()

    def log_message(self, *args):
        pass


def verify(url, password):
    admin = login(url, 'admin', password)

    def public(path, data, expected=200):
        client = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
        csrf = request(url + '/auth/csrf', client=client)
        return request(url + '/auth/' + path, 'POST', data, {csrf['headerName']: csrf['token']}, client, expected)

    def auth(username, pwd, method='ACCOUNT', expected=200):
        data = public('login', dict(username=username, password=pwd, loginType=method, clientId='web'), expected)
        if data:
            return {'Authorization': 'Bearer ' + data['accessToken']}

    def me(headers, expected=200):
        return request(url + '/auth/me', headers=headers, expected=expected)

    def batch(path, ids, expected=200, **body):
        return admin('employees/batch/' + path, 'POST' if path == 'resign' else 'PUT',
                     dict(employeeIds=ids, **body), expected)

    def create(name, **body):
        return admin('employees', 'POST', dict(name=name, **body), 201)['employee']

    root = me(auth('admin', password))
    assert root['isSuperAdmin'] and root['primaryDepartment'] is None and len(root['permissionCodes']) == 11
    assert 'org.employee.finance.manage' in root['permissionCodes']
    me({}, 401)
    parent = admin('departments', 'POST', dict(name='总公司'), 201)['id']
    a, b = [admin('departments', 'POST', dict(name=name, parentId=parent), 201)['id'] for name in ('工程部', '设计部')]
    role = admin('roles', 'POST', dict(code='VIEW', name='查看', permissionCodes=[
        'org.employee.read', 'org.account.manage']), 201)['role']['id']
    grant = dict(roleId=role, departmentId=b, scopeType='DEPARTMENT')
    pwd = secrets.token_urlsafe(22)
    active = dict(primaryDepartmentId=a, employmentStatus='ACTIVE')
    create('预留', employeeNo='ZD000001')
    person = dict(name='测试员工', additionalDepartmentIds=[b], phoneHidden=True, employeeType='EXTERNAL',
                  email=' USER@example.com ', phone='13800000000', managerId=1, **active)
    account = dict(loginName='worker', status='ACTIVE', password=pwd, loginMethod='PHONE')
    admin('employees', 'POST', dict(person, account=account, roleGrants=[grant, dict(roleId=999, scopeType='COMPANY')]), 404)
    assert sql("SELECT COUNT(*) FROM iam_account WHERE login_name='worker'") == '0'
    assert admin('employees?keyword=USER')['total'] == 0
    worker = create(**person, account=account, roleGrants=[grant])
    assert worker['employeeNo'] == 'ZD000002' and worker['phone'] is None and worker['phoneHidden']
    w = worker['id']
    wp = f'employees/{w}'
    assert not admin(wp)['account']['activated']
    pwd = first_login(url, 'worker', pwd)
    assert admin(wp)['account']['activated'] and admin(wp)['employee']['managerName'] == '系统管理员'
    assert admin('employees?keyword=13800000000')['total'] == admin('employees?phone=1380000')['total'] == 0
    assert admin('employees?keyword=user%40example.com&employeeType=EXTERNAL&activated=true')['total'] == 1
    assert admin(f'employees?departmentId={parent}&includeChildren=true&roleId={role}&sortBy=entryDate&sortOrder=DESC')['total'] == 1
    admin('employees?sortBy=password', expected=400)
    admin('employees?size=101', expected=400)
    admin(wp, 'PUT', dict(employeeNo='X', name='X', primaryDepartmentId=a), 400)
    admin(wp, 'PUT', dict(employeeNo='X', name='X', account=None), 400)
    edit = dict(employeeNo=worker['employeeNo'], name=worker['name'], email=worker['email'], phone=None, managerId=1)
    after = admin(wp, 'PUT', edit)
    assert after['employee']['phoneHidden'] and len(after['departments']) == 2 and len(after['roles']) == 1
    assert sql(f'SELECT phone FROM org_employee WHERE id={w}') == person['phone']
    auth('USER@example.com', pwd, 'EMAIL')
    auth('13800000000', pwd, 'ACCOUNT', 401)
    worker_auth = auth('+86 138-0000-0000', pwd, 'PHONE')
    assert me(worker_auth)['permissionCodes'] == ['org.employee.read']
    assert sql("SELECT login_type,client_id,last_login_at IS NOT NULL FROM iam_account WHERE login_name='worker'") == 'PHONE\tweb\t1'
    staff = login(url, 'worker', pwd)
    assert staff(f'employees?departmentId={a}')['total'] == 0
    entry, = staff(f'employees?departmentId={b}')['items']
    assert entry['primaryDepartment'] is None and entry['managerName'] is None
    assert 'roles' not in entry and 'accountStatus' not in entry and 'account' not in staff(wp)
    for path in ['employees?activated=false', 'employees?roleId=1', 'employees/activation-summary',
                 wp + '/finance', wp + '/effective-permissions']:
        staff(path, expected=403)
    admin('employees', 'POST', dict(name='重复手机号', phone='+8613800000000', **active,
                                    account=dict(account, loginName='duplicate')), 409)
    with ThreadPoolExecutor(4) as pool:
        assert len(set(pool.map(lambda n: create('并发' + str(n))['employeeNo'], range(4)))) == 4
    print('PASS: atomic provisioning, numbering, scoped search, masking, explicit login modes, identity')

    x = create('第二位', **active, additionalDepartmentIds=[b], phone='13900000000')['id']
    assert admin('employees?phone=13900')['items'][0]['phone'] == '139****0000'
    assert batch('manager', [w, x, x], managerId=1) == dict(total=2, affected=1, unchanged=1)
    batch('manager', [w, x], 400)
    batch('manager', [1], 409, managerId=x)
    batch('manager', [x], managerId=None)
    err = batch('account-status', [w, x], 409, status='FROZEN')
    assert err['code'] == 'EMPLOYEE_BATCH_CONFLICT' and err['errors'][0]['employeeId'] == x
    assert me(worker_auth)['employeeId'] == w
    assert batch('roles', [w, x], roleGrants=[grant])['affected'] == 1
    company = dict(roleId=role, scopeType='COMPANY')
    batch('roles', [w, x], roleGrants=[company])
    effective = admin(wp + '/effective-permissions')
    assert all(len(p['scopes']) == 1 and p['scopes'][0]['scopeType'] == 'COMPANY' for p in effective['permissions'])
    assert len(admin(f'employees?roleId={role}')['items'][0]['roles']) == 1
    batch('roles', [w, x], mode='REMOVE', roleGrants=[company])
    assert me(worker_auth)['permissionCodes'] == ['org.employee.read']
    batch('roles', [x], mode='REPLACE', roleGrants=[])
    assert not admin(f'employees/{x}/roles')
    batch('departments', [x], mode='CHANGE_PRIMARY', primaryDepartmentId=b)
    batch('departments', [w, x], 409, mode='ADD_ADDITIONAL', additionalDepartmentIds=[b])
    batch('departments', [x], mode='ADD_ADDITIONAL', additionalDepartmentIds=[a])
    batch('departments', [x], mode='REMOVE_ADDITIONAL', additionalDepartmentIds=[a])
    batch('departments', [x], mode='REPLACE', primaryDepartmentId=a, additionalDepartmentIds=[])
    batch('departments', [w, x], 409, mode='REPLACE', primaryDepartmentId=None, additionalDepartmentIds=[])
    assert admin(wp)['departments'][0]['departmentId'] == a
    batch('roles', [w], roleGrants=[dict(roleId=1, scopeType='COMPANY')])
    batch('account-status', [1, w], 409, status='FROZEN')
    assert me(worker_auth)['isSuperAdmin']
    batch('roles', [w], mode='REPLACE', roleGrants=[grant])
    assert not me(worker_auth)['isSuperAdmin']
    print('PASS: all batch modes, role deduplication, cycle prevention, last-admin rollback')

    bank = wp + '/bank-account'
    finance = wp + '/finance'
    admin(finance, expected=404)
    admin(bank, 'PUT', dict(bank='A'), 400)
    admin(bank, 'PUT', dict(bank='A', bankAccount=123), 400)
    admin(bank, 'PUT', dict(bank='A', bankAccount='001234567890'), 204)
    sql(f'UPDATE org_employee_finance SET loan_amount=10.50,refund_amount=2,accumulative_deduction_amount=0.99 WHERE employee_id={w}')
    admin(bank, 'PUT', dict(bank='B'), 204)
    data = admin(finance)
    assert data['balance'] == '7.51' and data['bankAccount'] == '********7890'
    assert sql(f'SELECT bank_account FROM org_employee_finance WHERE employee_id={w}') == '001234567890'
    admin(bank, 'PUT', dict(bank='A', bankAccount=data['bankAccount']), 400)
    admin(bank, 'PUT', dict(bank='A', loanAmount=100), 400)
    assert 'bank' not in json.dumps(admin(wp))
    print('PASS: independent bank writes, masking and generated balance')

    y = create('邀请', email='invited@example.com', **active,
               account=dict(loginMethod='EMAIL', sendInvitation=True))['id']
    yp = f'employees/{y}'
    invite = yp + '/activation-invitations'
    token = Gateway.messages[-1]['activationToken']
    assert Gateway.messages[-1]['destination'] == 'invited@example.com'
    new_password = secrets.token_urlsafe(20)

    def activate(value, expected):
        return public('activate', dict(activationToken=value, password=new_password), expected)

    admin(invite, 'POST', dict(channel='EMAIL'), 429)
    admin(yp + '/account', 'PUT', dict(loginName='invited', status='ACTIVE', password=new_password), 409)
    batch('account-status', [y], status='FROZEN', reason='测试')
    batch('account-status', [y], status='ACTIVE')
    assert admin(yp)['account']['status'] == 'PENDING'
    activate(token, 400)
    def resend(expected=200):
        sql('UPDATE iam_activation_invitation SET created_at=UTC_TIMESTAMP(6)-INTERVAL 61 SECOND')
        result = admin(invite, 'POST', dict(channel='EMAIL'), expected)
        assert result['sent'] == (expected == 200) and result['destination'] == 'i***@example.com'
        assert 'activationToken' not in result
        return Gateway.messages[-1]['activationToken']

    Gateway.fail = True
    failed = resend(202)
    activate(failed, 400)
    Gateway.fail = False
    sql('UPDATE iam_activation_invitation SET next_attempt_at=UTC_TIMESTAMP(6) WHERE next_attempt_at IS NOT NULL')
    for _ in range(100):
        if sql('SELECT COUNT(*) FROM iam_activation_invitation WHERE attempts=2 AND sent_at IS NOT NULL') == '1':
            break
        time.sleep(.2)
    else:
        raise AssertionError('invitation was not retried')
    assert Gateway.messages[-1]['activationToken'] != failed
    expired = resend()
    sql('UPDATE iam_activation_invitation SET expires_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND')
    activate(expired, 400)
    previous = resend()
    latest = resend()
    activate(previous, 400)
    request(url + '/auth/activate', 'POST', dict(activationToken=latest, password=new_password), expected=403)

    def compete(_):
        try:
            activate(latest, 204)
            return 204
        except AssertionError as ex:
            return ex.args[0][2]

    with ThreadPoolExecutor(2) as pool:
        assert sorted(pool.map(compete, range(2))) == [204, 400]
    activate(latest, 400)
    user = auth('invited@example.com', new_password, 'EMAIL')
    assert me(user)['employeeId'] == y
    summary = admin('employees/activation-summary')
    assert summary['activatedCount'] == 3 and summary['totalEmployees'] == 3 + summary['unactivatedCount']
    assert summary['activationLimit'] is None
    batch('account-status', [w], status='FROZEN', reason='临时')
    me(worker_auth, 401)
    assert not admin(wp + '/effective-permissions')['accessEnabled']
    batch('account-status', [w], status='ACTIVE')
    auth('13800000000', pwd, 'PHONE')
    batch('resign', [w, y], reason='离职')
    assert batch('resign', [w, y], reason='重复')['unchanged'] == 2
    assert sql(f'SELECT resignation_reason FROM org_employee WHERE id={w}') == '离职'
    me(user, 401)
    auth('13800000000', pwd, 'PHONE', 401)
    # 变更接收地址时，先前发出的令牌即刻作废。仅开通 PHONE 的号码可用于手机号登录。
    candidate = create('待激活', email='first@example.com', **active,
                       account=dict(sendInvitation=True, loginMethod='EMAIL'))
    old = Gateway.messages[-1]['activationToken']
    cp = 'employees/' + str(candidate['id'])
    admin(cp, 'PUT', dict(employeeNo=candidate['employeeNo'], name=candidate['name'], email='second@example.com'))
    activate(old, 400)
    admin(cp, 'PUT', dict(employeeNo=candidate['employeeNo'], name=candidate['name'], phone='13800138000',
                          email='second@example.com'))
    admin(cp + '/activation-invitations', 'POST', dict(channel='SMS'), 503)
    admin('employees', 'POST', dict(name='未配置短信', phone='13800138001', **active,
                                    account=dict(loginMethod='PHONE', sendInvitation=True)), 503)
    assert admin('employees?phone=13800138001')['total'] == 0
    promoted = create('无部门超管', employmentStatus='ACTIVE', roleGrants=[dict(roleId=1, scopeType='COMPANY')],
                      account=dict(loginName='backup', password=pwd))
    assert not admin('employees/' + str(promoted['id']))['departments']
    assert me(auth('backup', first_login(url, 'backup', pwd)))['isSuperAdmin']
    print('PASS: changed recipient, unavailable SMS gateway, atomic departmentless admin creation')
    print('PASS: retry, expiration, rotation, single-use activation, CSRF, statistics, freeze and resignation')


if __name__ == '__main__':
    with ThreadingHTTPServer(('127.0.0.1', 0), Gateway) as gateway:
        Thread(target=gateway.serve_forever, daemon=True).start()
        ENV['CRM_ACTIVATION_EMAIL_URL'] = f'http://127.0.0.1:{gateway.server_port}/'
        ENV.pop('CRM_ACTIVATION_EMAIL_KEY', None)
        ENV.pop('CRM_ACTIVATION_SMS_URL', None)
        password = secrets.token_urlsafe(24)
        with test_database(), tempfile.TemporaryDirectory() as directory, server(Path(directory), password) as url:
            verify(url, password)
        gateway.shutdown()
