"""Read-only object catalog. Run against an isolated temporary MySQL schema."""
import secrets
import tempfile
from pathlib import Path
from urllib.parse import quote

from super_admin import (DEFAULT_PASSWORD, configure_default_password, first_login, login,
                         request, server, sql, test_database)


def verify(url, password):
    admin = login(url, 'admin', password)
    root, child = 'CustomObject285__c', 'CustomObject286__c'
    paths = ['objects', *['objects/' + child + suffix for suffix in ('', '/fields', '/relations', '/business-types')]]
    for path in paths:
        request(url + '/org/' + path, expected=401)

    tree = admin('objects')
    children = [c for item in tree for c in item['children']]
    assert len(tree) == 101 and len(children) == 69
    assert all(not item['parentCode'] for item in tree)
    assert all(c['parentCode'] == item['code'] and not c['children'] for item in tree for c in item['children'])
    assert [item['name'] for item in tree] == sorted(item['name'] for item in tree)
    by_code = admin('objects?sortBy=code&sortOrder=DESC')
    for siblings in [by_code] + [item['children'] for item in by_code]:
        codes = [item['code'] for item in siblings]
        assert codes == sorted(codes, reverse=True)
    parent, = admin('objects?keyword=' + quote(' 物资调拨明细 '))
    assert parent['code'] == root and [c['code'] for c in parent['children']] == [child]
    assert admin('objects?keyword=' + quote('物品调拨单')) == [parent]
    assert admin('objects?keyword=does-not-exist') == []
    admin('objects?sortBy=table_name', expected=400)
    admin('objects?sortOrder=other', expected=400)
    for path in paths[1:]:
        admin(path.replace(child, 'crm_goods_transfer_line'), expected=404)
    admin('objects/sys_object', expected=404)
    admin('objects/' + child.lower(), expected=404)
    admin('objects', 'POST', {}, 405)
    info = admin('objects/' + child)
    assert info['parentCode'] == root and info['objectType'] == '子对象'
    assert all(info[key] is None for key in ('description', 'icon', 'developmentStatus',
                                            'createdBy', 'createdAt', 'updatedBy', 'updatedAt'))
    assert admin('objects/' + child + '/business-types') == []
    configured, = admin('objects/' + root + '/business-types')
    assert configured['name'] == '测试类型' and configured['enabled'] is False and configured['createdAt'] is None
    print('PASS: catalog tree, search, sort, read-only endpoints, metadata and configured business types')

    fields = {item['code']: admin('objects/' + item['code'] + '/fields') for item in tree + children}
    assert len(fields) == 170 and sum(map(len, fields.values())) == 4424
    matter = fields.pop('accountingMatter')
    assert len(matter) == 29 and sum(f['name'] == '来源单据' for f in matter) == 1
    assert all(f['apiName'] is None and f['isTitle'] is None for f in matter)
    for items in fields.values():
        assert [f['apiName'] for f in items if f['isTitle']] == ['name']
        assert all(f['apiName'] for f in items)
    assert fields[child][-1] == dict(name='编号', fieldType='编号', apiName='name', description=None, isTitle=True)

    links = admin('objects/accountingMatter/relations')
    sources = [r for r in links['upstream'] if r['fieldName'] == '来源单据']
    assert len(sources) == len({r['objectCode'] for r in sources}) == 11
    assert all(r['deleteRule'] == 'CASCADE' and r['fieldApiName'] is None for r in sources)
    for direction in ('upstream', 'downstream'):
        reversal, = [r for r in links[direction] if r['objectCode'] == 'accountingMatter']
        assert reversal['fieldName'] == '红冲事项单' and reversal['deleteRule'] == 'CASCADE'
    restricted = [r['fieldName'] for r in links['upstream'] if r['deleteRule'] in ('RESTRICT', 'NO ACTION')]
    assert set(restricted) == {'客户', '项目', '分供方', '往来单位'}
    bill = admin('objects/CustomObject237__c/relations')
    assert sorted(r['fieldApiName'] for r in bill['upstream']) == ['parentData', 'parent__s']
    master, = admin('objects/' + child + '/relations')['upstream']
    assert master['objectCode'] == root and master['relationType'] == '主子明细'
    assert any(r['objectCode'] == child and r['fieldApiName'] == 'parent__s'
               for r in admin('objects/' + root + '/relations')['downstream'])
    print('PASS: 4424 logical fields, primary titles, composite keys, dynamic sources and self-references')

    configure_default_password()
    dept = admin('departments', 'POST', dict(name='部门'), 201)['id']
    person = admin('employees', 'POST', dict(name='员工', employmentStatus='ACTIVE',
                   primaryDepartmentId=dept, account=dict(loginName='staff')), 201)['employee']
    staff = login(url, 'staff', first_login(url, 'staff', DEFAULT_PASSWORD))
    for path in paths:
        staff(path, expected=403)
    grants = f"employees/{person['id']}/roles"
    grant = admin(grants, 'POST', dict(roleId=1, scopeType='COMPANY'), 201)
    assert staff('objects/' + child) == info
    admin(grants + '/' + str(grant['id']), 'DELETE', expected=204)
    staff('objects/' + child, expected=403)
    # Only changes to the directory invalidate the cached metadata in a running instance.
    sql("ALTER TABLE crm_goods_transfer_line COMMENT='物资调拨明细 · 测试类型 · CustomObject286__c'")
    assert admin('objects/' + child)['objectType'] == '子对象'
    sql(f"UPDATE sys_object SET name='临时改名' WHERE code='{child}'")
    refreshed = admin('objects/' + child)
    assert refreshed['name'] == '临时改名' and refreshed['objectType'] == '测试类型'
    sql(f"DELETE FROM sys_object WHERE code='{child}'")
    admin('objects/' + child, expected=404)
    assert not any(r['objectCode'] == child for r in admin('objects/' + root + '/relations')['downstream'])
    sql("INSERT INTO sys_object(code,name,table_name) VALUES('missing','缺失表','crm_missing')")
    admin('objects', expected=503)
    sql("DELETE FROM sys_object WHERE code='missing'")
    assert len(admin('objects')) == 101
    print('PASS: live authorization, cached catalog refresh and removal of unregistered targets')


if __name__ == '__main__':
    password = secrets.token_urlsafe(24)
    with test_database(), tempfile.TemporaryDirectory() as directory:
        home = Path(directory)
        (home / 'application.yml').write_text("""
crm:
  objects:
    business-types:
      "[CustomObject285__c]":
        - name: 测试类型
          enabled: false
""", encoding='utf-8')
        with server(home, password) as url:
            verify(url, password)
