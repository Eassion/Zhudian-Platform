"""Run after ./mvnw verify. Uses an isolated temporary schema on local MySQL."""
import json
import os
import re
import secrets
import subprocess
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from http.cookiejar import CookieJar
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener

ROOT = Path(__file__).resolve().parents[1]
USER = os.getenv('CRM_DB_USER', 'root')
PORT = str(int(os.getenv('CRM_TEST_DB_PORT', '3306')))
MYSQL = ['mysql', '--default-character-set=utf8mb4', '-h', '127.0.0.1', '-P', PORT, '-u', USER, '-BN']
DB = 'crm_admin_test_' + secrets.token_hex(8)
DEFAULT_PASSWORD = secrets.token_urlsafe(24)
ENV = dict(os.environ, MYSQL_PWD=os.getenv('CRM_DB_PASSWORD', ''))


def sql(statement):
    return subprocess.check_output(MYSQL + [DB, '-e', statement], env=ENV, text=True).strip()


def request(url, method='GET', body=None, headers=None, client=None, expected=200, response_headers=None):
    client = client or build_opener(ProxyHandler({}))
    data = json.dumps(body).encode() if body is not None else None
    req = Request(url, method=method, data=data, headers={'Content-Type': 'application/json', **(headers or {})})
    try:
        response = client.open(req, timeout=10)
    except HTTPError as ex:
        response = ex
    with response:
        assert response.code == expected, (method, url, response.code, expected)
        if response_headers is not None:
            response_headers.update(response.headers)
        raw = response.read()
        return json.loads(raw) if raw else None


def first_login(url, username, initial):
    client = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
    csrf = request(url + '/auth/csrf', client=client)
    headers = {csrf['headerName']: csrf['token']}
    result = request(url + '/auth/login', 'POST', dict(username=username, password=initial), headers, client)
    assert result['activationRequired']
    headers['Authorization'] = 'Bearer ' + result['accessToken']
    request(url + '/auth/me', headers=headers, expected=403)
    request(url + '/org/page-watermark', headers=headers, expected=403)
    for invalid in (initial, 'short', '🙂' * 5, '密' * 25):
        request(url + '/auth/first-login', 'POST', dict(password=invalid), headers, client, 400)
        csrf = request(url + '/auth/csrf', client=client)
        headers[csrf['headerName']] = csrf['token']
    password = secrets.token_urlsafe(4)
    request(url + '/auth/first-login', 'POST', dict(password=password), headers, client, 204)
    request(url + '/auth/me', headers=headers, expected=401)
    return password


def login(url, username, password, expected=200):
    client = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
    csrf = request(url + '/auth/csrf', client=client)
    result = request(url + '/auth/login', 'POST', dict(username=username, password=password),
                     {csrf['headerName']: csrf['token']}, client, expected)
    if result:
        return lambda path, method='GET', body=None, expected=200, headers=None, response_headers=None: request(
            url + '/org/' + path, method, body, {'Authorization': 'Bearer ' + result['accessToken'], **(headers or {})},
            expected=expected, response_headers=response_headers)


@contextmanager
def server(home, password=None, *, baseline=False):
    env = dict(ENV, CRM_DB_USER=USER, CRM_SERVER_ADDRESS='127.0.0.1', CRM_SERVER_PORT='0',
               CRM_DB_URL=f'jdbc:mysql://127.0.0.1:{PORT}/{DB}?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true')
    env.pop('CRM_INITIAL_ADMIN_PASSWORD', None)
    if baseline:
        env.update(SPRING_FLYWAY_BASELINE_ON_MIGRATE='true', SPRING_FLYWAY_BASELINE_VERSION='1')
    if password is not None:
        env['CRM_INITIAL_ADMIN_PASSWORD'] = password
    jar, = (ROOT / 'target').glob('crm-backend-*.jar')
    with tempfile.TemporaryFile(mode='w+') as log:
        process = subprocess.Popen(['java', f'-Duser.home={home}', '-jar', str(jar)], env=env,
                                   cwd=home, stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(1200):
                log.seek(0)
                output = log.read()
                port = re.search(r'Tomcat started on port (\d+)', output)
                if process.poll() is not None:
                    raise AssertionError(output[-2500:])
                if port and sql("SELECT COUNT(*) FROM iam_group_member m JOIN iam_permission_group g ON g.id=m.group_id WHERE g.system_key='SUPER_ADMIN'") not in ('0',''):
                    yield f'http://127.0.0.1:{port[1]}/api'
                    return
                time.sleep(.1)
            raise AssertionError('Startup timeout')
        finally:
            process.terminate()
            process.wait(timeout=15)


def admins(api, employee_ids, expected=200):
    path = 'permission-groups/' + sql("SELECT id FROM iam_permission_group WHERE system_key='SUPER_ADMIN'") + '/administrators'
    h = {}
    api(path,response_headers=h)
    return api(path,'PUT',dict(employeeIds=employee_ids),expected,{'If-Match':h['ETag']})


def verify(url, password):
    admin = login(url, 'admin', password)
    assert admin('departments/tree') == []
    admin('employees/1',expected=404)
    admin('roles/1',expected=404)
    assert not admin('employees')['items'] and not admin('roles')
    assert sql('SELECT COUNT(*) FROM iam_role_permission') == '0'
    sql("INSERT INTO iam_permission(code,name) VALUES('test.new','new')")
    admins(admin, [],409)
    admins(admin, [1,999],409)
    print('PASS: hidden bootstrap, protected role and last administrator')

    dept = admin('departments', 'POST', dict(code='HQ', name='HQ'), 201)['id']
    person = dict(employeeNo='E2', name='Staff', employmentStatus='ACTIVE')
    admin('employees', 'POST', person, 409)
    emp = admin('employees', 'POST', dict(person, primaryDepartmentId=dept), 201)['employee']['id']
    path = f'employees/{emp}'
    admin(path + '/departments', 'PUT', {}, 409)
    account = dict(loginName='staff', status='ACTIVE')
    admin(path + '/account', 'PUT', dict(account, password=secrets.token_urlsafe(20)), 400)
    admin(path + '/account', 'PUT', account)
    staff_password = first_login(url, 'staff', DEFAULT_PASSWORD)
    staff = login(url, 'staff', staff_password)
    staff('employees', expected=403)
    scoped = admin('roles', 'POST', dict(code='STAFF', name='Staff', permissionCodes=['org.employee.read']), 201)
    admin(path + '/roles', 'POST', dict(roleId=scoped['role']['id'], scopeType='DEPARTMENT', departmentId=dept), 201)
    assert staff('employees')['total'] == 1
    staff('employees/1', expected=404)
    grant = dict(roleId=1, scopeType='COMPANY')
    staff(path + '/roles', 'POST', grant, 403)
    admin(path+'/roles','POST',grant,404)
    admins(admin,[1,emp])
    assert staff('employees')['total']==1
    assert 'test.new' in [p['code'] for p in admin(path+'/effective-permissions')['permissions']]
    admin(path+'/departments','PUT',{})
    admins(admin,[1],409)
    admin(path+'/departments','PUT',dict(primaryDepartmentId=dept))
    admins(admin,[1])
    staff('employees',expected=401)
    admins(admin,[1,emp])
    admin(path+'/account','PUT',dict(account,status='FROZEN'))
    admins(admin,[emp],409)
    admin(path+'/account','PUT',account)
    print('PASS: promotion, demotion, session revocation and frozen administrator')
    return path, staff_password


def configure_default_password():
    sql(f"""UPDATE sys_config SET config_value=JSON_QUOTE('{DEFAULT_PASSWORD}'), version=version+1
            WHERE config_key='security.default_password'""")


def run(home):
    # Windows lacks POSIX mode bits. Use the supported explicit password path there.
    password = secrets.token_urlsafe(24) if os.name == 'nt' else None
    with server(home, password) as url:
        if password is None:
            file, = (home / '.crm').glob('initial-admin-*.txt')
            assert file.stat().st_mode & 0o777 == 0o600
            password = file.read_text().strip()
        else:
            assert not list((home / '.crm').glob('initial-admin-*.txt'))
        assert sql("SELECT COUNT(*) FROM iam_account WHERE password_hash LIKE '{bcrypt}%'") == '1', sql('SELECT COUNT(*),MAX(LENGTH(password_hash)) FROM iam_account')
        assert sql("SELECT COUNT(*) FROM flyway_schema_history WHERE success AND type='SQL' AND version IN ('1','2')") == '2'
        configure_default_password()
        initial = login(url, 'admin', password)
        changed = secrets.token_urlsafe(24)
        initial('administrators/me/password', 'PUT', dict(currentPassword=password, newPassword=changed), 204)
        initial('roles', expected=401)
        password = changed
        path, staff_password = verify(url, password)
    other_password = secrets.token_urlsafe(20)
    with server(home, other_password) as first, server(home, other_password) as second:
        login(first, 'admin', other_password, 401)
        admin, staff = login(first, 'admin', password), login(second, 'staff', staff_password)
        assert sql('SELECT COUNT(*) FROM iam_account') == '2'
        route = 'permission-groups/' + sql("SELECT id FROM iam_permission_group WHERE system_key='SUPER_ADMIN'") + '/administrators'
        h = {}
        admin(route,response_headers=h)
        def transfer(api, employee):
            try:
                api(route,'PUT',dict(employeeIds=[employee]),headers={'If-Match':h['ETag']})
                return 200
            except AssertionError as error:
                return error.args[0][2]
        with ThreadPoolExecutor(2) as pool:
            attempts = [pool.submit(transfer,admin,1),pool.submit(transfer,staff,int(path.split('/')[1]))]
            outcomes = sorted(x.result() for x in attempts)
            assert outcomes[0]==200 and outcomes[1] in (401,403,412), outcomes
        assert sql('SELECT COUNT(*) FROM iam_group_member')=='1'
        print('PASS: restart preserves password and two instances cannot disable both administrators')


@contextmanager
def test_database():
    subprocess.run(MYSQL + ['-e', 'CREATE DATABASE ' + DB], env=ENV, check=True)
    try:
        yield
    finally:
        subprocess.run(MYSQL + ['-e', 'DROP DATABASE ' + DB], env=ENV, check=True)


def verify_business_tables():
    def reject(statement, code):
        result = subprocess.run(MYSQL + [DB, '-e', statement], env=ENV, capture_output=True, text=True)
        assert result.returncode and f'ERROR {code} ' in result.stderr, (statement, result.stderr)

    assert sql("SELECT success FROM flyway_schema_history WHERE version='3'") == '1'
    assert sql("SELECT success FROM flyway_schema_history WHERE version='4'") == "1"
    assert sql("SELECT COUNT(*) FROM sys_object WHERE parent_code IS NULL") == "101"
    assert sql("SELECT COUNT(*) FROM iam_permission_group WHERE system_key IS NOT NULL") == "6"
    assert sql("SELECT COUNT(*) FROM iam_group_member") == "1"
    assert sql("SELECT COUNT(*) FROM iam_group_action") == "4356"
    assert sql("""SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                  AND LEFT(table_name,4)='crm_' AND column_name='master_id' AND is_nullable='NO'""") == '69'
    sql("""INSERT INTO crm_general_contract (id) VALUES (1),(2);
           INSERT INTO crm_general_contract_bill (id,master_id) VALUES (1,1);
           INSERT INTO crm_general_contract_bill (master_id,parent_id) VALUES (1,1)""")
    reject("INSERT INTO crm_general_contract_bill (master_id,parent_id) VALUES (2,1)", 1452)
    reject("INSERT INTO crm_general_contract_bill (master_id) VALUES (99)", 1452)
    sql("""INSERT INTO crm_customer (id) VALUES (1);
           INSERT INTO crm_collection (id) VALUES (1);
           INSERT INTO crm_petty_cash_return (id) VALUES (1);
           INSERT INTO crm_accounting_matter (id,customer_id,source_collection_id) VALUES (1,1,1);
           INSERT INTO crm_accounting_matter (reversed_matter_id) VALUES (1)""")
    reject("DELETE FROM crm_customer WHERE id=1", 1451)
    reject("UPDATE crm_accounting_matter SET source_petty_cash_return_id=1 WHERE id=1", 1644)
    reject("INSERT INTO crm_accounting_matter (source_collection_id,source_petty_cash_return_id) VALUES (1,1)", 1644)
    sql("DELETE FROM crm_collection WHERE id=1")
    assert sql("SELECT COUNT(*) FROM crm_accounting_matter") == '0'
    print('PASS: master records, tree boundaries, source exclusivity and reversal cascades')


def verify_upgrade(home):
    with (ROOT / 'src/main/resources/db/migration/V1__init_organization.sql').open() as schema:
        subprocess.run(MYSQL + [DB], env=ENV, stdin=schema, check=True)
    sql("""INSERT INTO iam_account (login_name,password_hash,status,updated_at)
           VALUES ('admin','legacy-hash','ACTIVE','2025-01-01');
           INSERT INTO iam_role(code,name,updated_at) VALUES ('roleApi351','Legacy','2025-01-01');
           INSERT INTO org_employee (account_id,employee_no,name,employment_status)
           VALUES (1,'ZD000042','Admin','ACTIVE');
           INSERT INTO iam_employee_role (employee_id,role_id,scope_type) VALUES (1,1,'COMPANY')""")
    with server(home, baseline=True):
        assert sql("SELECT type FROM flyway_schema_history WHERE version='1' AND success") == 'BASELINE'
        assert sql("SELECT COUNT(*) FROM iam_account WHERE id=1 AND activated AND password_hash='legacy-hash' "
                   "AND updated_at='2025-01-01' AND activated_at=updated_at") == '1'
        assert sql("SELECT last_number FROM iam_role_code_sequence WHERE id=1") == '351'
        assert sql("SELECT COUNT(*) FROM iam_role WHERE code='roleApi351' AND role_type IS NULL "
                   "AND version=1 AND updated_at='2025-01-01'") == '1'
        assert sql("SELECT next_value FROM org_employee_sequence WHERE prefix='ZD'") == '43'
        assert sql("SELECT COUNT(*) FROM iam_employee_role WHERE employee_id=1 AND role_id=1") == '0'
        assert sql("SELECT COUNT(*) FROM iam_group_member WHERE employee_id=1")=='1'
        assert sql("SELECT identity_kind FROM org_employee WHERE id=1")=='PERSON'
        assert sql("SELECT COUNT(*) FROM iam_permission") == '11'
        print('PASS: Flyway upgrade preserves credentials, timestamps, grants and employee numbers')


if __name__ == '__main__':
    with test_database(), tempfile.TemporaryDirectory() as directory:
        run(Path(directory))
    with test_database(), tempfile.TemporaryDirectory() as directory:
        verify_upgrade(Path(directory))
        verify_business_tables()
