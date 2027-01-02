const $ = selector => document.querySelector(selector)
const root = '/api/org/permission-groups'
const types = {employeeIds:'员工', departmentIds:'部门', roleIds:'角色'}
const verbs = {}
const scopes = {SELF:'仅本人', DEPARTMENT:'本部门', DEPARTMENT_TREE:'本部门及下级',
  COMPANY:'全企业', CUSTOM:'指定部门', CUSTOM_TREE:'指定部门及下级'}
let revision, managed, roster, token, original, draft, current, etag, groups, objects, options, refreshing

function node(tag, text, props={}) {
  return Object.assign(document.createElement(tag), {textContent:text}, props)
}
const button = (text, onclick) => node('button', text, {onclick})
function message(text='', success=false) {
  $('#message').textContent = text
  $('#message').classList.toggle('success',success)
  $('#message').hidden = !text
}
function task(fn) {
  return async () => {
    message()
    document.body.inert = true
    try { await fn() } catch (e) { message(e.message) }
    finally { document.body.inert = false }
  }
}

async function auth(path, body) {
  const csrf = await (await fetch('/api/auth/csrf')).json()
  const r = await fetch('/api/auth/'+path, {method:'POST', body:JSON.stringify(body),
    headers:{'Content-Type':'application/json', [csrf.headerName]:csrf.token}})
  if (!r.ok) throw Error(path==='login' ? '账号或密码错误' : '登录已过期，请重新登录')
  if (path==='logout') return
  const data = await r.json()
  if (data.activationRequired) throw Error('请先在员工登录入口完成首次改密')
  token = data.accessToken
}
async function api(url, method='GET', body, retry=true) {
  const headers = {Authorization:'Bearer '+token,'Content-Type':'application/json'}
  if (revision && method!=='GET') headers['X-Object-Catalog-Version']=revision
  if (method==='PUT' || method==='DELETE' || body?.copyFromGroupId) headers['If-Match'] = etag
  const r = await fetch(url,{method, headers, body:JSON.stringify(body)})
  if (r.status===401 && retry) {
    refreshing ??= auth('refresh').finally(() => refreshing=null)
    await refreshing
    return api(url,method,body,false)
  }
  const data = await r.json().catch(()=>null)
  if (r.status===412) throw Error('权限组已变化，请取消当前编辑并重新核对。')
  if (!r.ok) throw Error(data?.detail || (r.status===403 ? '需要超级管理员权限' : '请求失败 '+r.status))
  const version=r.headers.get('X-Object-Catalog-Version')
  if (version && revision && version!==revision) throw Error('操作目录已变化，请刷新后重新核对。')
  if (url===root+'/objects') revision=version
  return {data, tag:r.headers.get('ETag')}
}
async function allPages(path) {
  const items = []
  for (let page=0;;page++) {
    const {data} = await api(path+(path.includes('?')?'&':'?')+'size=100&page='+page)
    items.push(...data.items)
    if (!data.items.length || items.length>=data.total) return items
  }
}

async function start() {
  objects = (await api(root+'/objects')).data.map(o=>({...o,id:o.code}))
  for (const o of objects) for (const p of o.permissions) verbs[p.actionCode]=p.actionName
  groups = await allPages(root)
  options = {
    departmentIds:(await api('/api/org/departments?enabled=true')).data,
    roleIds:(await api('/api/org/roles?roleType=STANDARD')).data.filter(r=>r.enabled && !r.builtin),
    employeeIds:(await allPages('/api/org/employees?status=ACTIVE')).map(e=>({id:e.id,name:e.name+' · '+e.employeeNo}))
  }
  $('#login').hidden = true
  $('main').hidden = $('#logout').hidden = false
  renderList()
  if (groups.length) await openGroup(groups[0].id)
}
$('#login').onsubmit = event => {
  event.preventDefault()
  task(async()=>{
    const form = $('#login')
    await auth('login',Object.fromEntries(new FormData(form)))
    form.reset()
    await start()
  })()
}
$('#logout').onclick = task(async()=>{
  if (discard()) { await auth('logout'); window.onbeforeunload=null; location.reload() }
})

function renderList() {
  const rows = groups.filter(g=>(g.name+' '+g.code).includes($('#filter').value.trim()) &&
    (!$('#state').value || String(g.enabled)===$('#state').value))
  $('nav').replaceChildren(...rows.map(g=>{
    const entry = button(g.name, task(()=>openGroup(g.id)))
    entry.classList.toggle('active',current===g.id)
    entry.append(node('span',g.enabled?'启用':'停用',{className:g.enabled?'on':''}))
    return entry
  }))
  if (!rows.length) $('nav').append(node('p',groups.length?'没有匹配的权限组，请调整筛选。':'还没有权限组。'))
}
$('#filter').oninput = $('#state').onchange = renderList
function discard() {
  return JSON.stringify(original)===JSON.stringify(draft) || confirm('放弃未保存的修改？')
}
async function openGroup(id) {
  if (!discard()) return
  let data
  if (id) {
    const response = await api(root+'/'+id)
    data = response.data
    etag = response.tag
    for (const ref of data.managed ? [] : data.references) {
      const key = {EMPLOYEE:'employeeIds', ROLE:'roleIds', DEPARTMENT:'departmentIds'}[ref.type]
      if (!options[key].some(x=>x.id===ref.id))
        options[key].push({id:ref.id, name:ref.name, disabled:!ref.active})
    }
  }
  const code = data?.code ?? (await api(root+'/suggested-code')).data.code
  current = id
  original = {code,description:data?.description??'',name:data?.name??'',enabled:data?.enabled??false,
    members:data?.members??{employeeIds:[],departmentIds:[],roleIds:[]},actions:data?.actions??[],
    selected:data?.objectCodes??[]}
  draft = structuredClone(original)
  $('#name').value = draft.name
  $('#code').value = code
  $('#code').readOnly = !!id
  $('#description').value = draft.description
  $('#audit').textContent = id ? '版本 '+data.version+'　创建人 '+(data.createdBy??'—')+' · '+data.createdAt.replace('T',' ').slice(0,16)
    +'　修改人 '+(data.updatedBy??'—')+' · '+data.updatedAt.replace('T',' ').slice(0,16) : ''
  $('#enabled').checked = draft.enabled
  $('#title').textContent = draft.name || '新建权限组'
  managed = !!data?.managed
  $('#handover').hidden=!managed
  roster=managed ? await api(root+'/'+id+'/administrators') : null
  $('#name').readOnly=!!data?.systemKey
  $('#copy').hidden = !id || managed
  $('#delete').hidden = !id || !!data?.systemKey
  $('#save').hidden = managed
  for (const key of ['enabled','description','objects']) $('#'+key).disabled=managed
  $('#search').value = ''
  $('#empty').hidden = true
  $('#editor').hidden = false
  renderList()
  render()
}
$('#create').onclick = task(()=>openGroup(null))
$('#code').oninput = e=>draft.code=e.target.value
$('#description').oninput = e=>draft.description=e.target.value
$('#copy').onclick = task(async()=>{
  if (!discard()) return
  const name = prompt('复制已保存的对象权限，副本默认停用且不含成员。请输入新组名', original.name+'副本')?.trim()
  if (!name) return
  const {data} = await api(root,'POST',{name,copyFromGroupId:current})
  original=draft
  groups=await allPages(root)
  await openGroup(data.id)
  message('已复制，请配置成员后启用。',true)
})
$('#name').oninput = e=>draft.name=e.target.value
$('#enabled').onchange = e=>draft.enabled=e.target.checked
$('#cancel').onclick = task(async()=>{
  if (current) await openGroup(current)
  else if (discard()) {
    original = draft = undefined
    $('#editor').hidden = true
    $('#empty').hidden = false
  }
})
window.onbeforeunload = e=>{
  if (JSON.stringify(original)!==JSON.stringify(draft)) e.preventDefault()
}

// 双栏弹窗只操作临时集合，确定后才改页面草稿。
function pick(title, choices, ids, apply) {
  const selected = new Set(ids)
  const fields = [0,1].map(()=>node('input','',{type:'search',placeholder:'搜索'}))
  function draw() {
    $('#panes').replaceChildren(...fields.map((field, side)=>{
      const right = side===1
      const pane = node('section','')
      const list = node('div','')
      const available = choices.filter(o=>selected.has(o.id)===right)
      const move = items=>{
        for (const item of items) {
          if (right) selected.delete(item.id)
          else if (!item.disabled) selected.add(item.id)
        }
        draw()
      }
      const show = ()=>{
        const filtered = available.filter(o=>o.name.includes(field.value.trim()))
        list.replaceChildren(...filtered.map(o=>{
          const item = button(o.name+(o.disabled?(right?'（已失效）':'（不可选）'):''),()=>move([o]))
          item.disabled = !right && o.disabled
          return item
        }))
        all.onclick = ()=>move(filtered)
      }
      const all = button(right?'移除筛选结果':'加入筛选结果')
      field.oninput = show
      pane.append(node('b',(right?'已选 ':'可选 ')+available.length),field,all,list)
      show()
      return pane
    }))
  }
  draw()
  $('#pickerTitle').textContent = title
  $('#confirm').onclick = task(async()=>{
    $('dialog').close()
    if (await apply([...selected])!==false) render()
  })
  $('dialog').showModal()
}
$('#close').onclick = ()=>$('dialog').close()
$('#handover').onclick = task(async()=>{
  const route=root+'/'+current+'/administrators'
  const {data,tag}=await api(route)
  const selected=data.members.map(m=>m.employeeId)
  const people=(await allPages('/api/org/employees?status=ACTIVE')).filter(e=>!selected.includes(e.id))
    .map(e=>({id:e.id,name:e.name+' · '+e.employeeNo,disabled:!e.activated || e.accountStatus!=='ACTIVE'}))
  for (const m of data.members) people.push({id:m.employeeId,name:m.name+(m.bootstrap?'（初始账号）':'')})
  pick('管理超级管理员',people,selected,async ids=>{
    if (!ids.length) throw Error('至少保留一名可登录的超级管理员')
    if (!confirm('确认更新超级管理员名单？撤销的管理员会被登出，移除初始账号会将其停用。')) return false
    etag=tag
    const me=(await api('/api/auth/me')).data
    await api(route,'PUT',{employeeIds:ids})
    if (!ids.includes(me.employeeId)) { location.reload(); return false }
    groups=await allPages(root)
    await openGroup(current)
    return false
  })
})
$('#objects').onclick = ()=>pick('设置授权范围',objects,draft.selected,ids=>{
  if (draft.actions.some(a=>!ids.includes(a.objectCode)) && !confirm('一并移除取消选择的对象及其全部操作？')) return false
  draft.selected = ids
  draft.actions = draft.actions.filter(a=>ids.includes(a.objectCode))
})
const object = code=>objects.find(o=>o.code===code)
const labels = (key,ids)=>ids.map(id=>{
  const o = options[key].find(x=>x.id===id)
  return (o?.name??id)+(o?.disabled?'（已失效）':'')
}).join('、')
const range = a=>a ? (scopes[a.scopeType]||(a.actionCode==='VIEW'?'请选择范围':'同查看范围'))+' '+labels('departmentIds',a.departmentIds) : '未授权'
const depends = (code,op)=>object(code).permissions.find(p=>p.actionCode===op)?.requiresView
function revoke(code,op) {
  draft.actions=draft.actions.filter(a=>a.objectCode!==code ||
    (a.actionCode!==op && !(op==='VIEW' && depends(code,a.actionCode))))
}
const rules = code=>draft.actions.filter(a=>a.objectCode===code)
function render() {
  $('#members').replaceChildren(...Object.entries(types).map(([key,label])=>{
    const ids = draft.members[key]
    const row = node('div','',{className:'row'})
    row.append(node('b',label+' · '+ids.length),node('span',labels(key,ids)||'未选择'),
      button('选择'+label,()=>pick('选择'+label,options[key],ids,next=>draft.members[key]=next)))
    return row
  }))
  $('#hint').textContent = (!draft.actions.length || !Object.values(draft.members).some(ids=>ids.length))
    ? '缺少成员或授权，当前没有员工通过该组获得权限。':''
  const opened = new Set([...document.querySelectorAll('details[open]')].map(d=>d.id))
  $('#bulk').disabled=managed || !draft.selected.some(code=>object(code).actions.length)
  $('#actions').replaceChildren(...draft.selected.map(code=>{
    const target = object(code), actions = rules(code), view = actions.find(a=>a.actionCode==='VIEW')
    const block = node('details','',{id:code,open:opened.has(code)||!actions.length})
    const summary = node('summary',target.name)
    summary.append(node('span', actions.map(a=>verbs[a.actionCode]).join('、')+'　查看范围 · '+range(view)))
    block.append(summary)
    if (!target.actions.length) block.append(node('p','暂未开放操作，可保留对象。'))
    for (const perm of target.permissions) {
      const op = perm.actionCode
      const a = actions.find(x=>x.actionCode===op)
      if (!a && !perm.enabled) continue
      const row = node('div','',{className:'row'})
      const label = node('label',perm.actionName)
      const check = node('input','',{type:'checkbox',checked:!!a,disabled:managed || !a && (!view && perm.requiresView || !perm.enabled)})
      check.onchange = ()=>{
        if (!a) draft.actions.push({objectCode:code,actionCode:op,scopeType:null,departmentIds:[]})
        else if (op!=='VIEW') draft.actions.splice(draft.actions.indexOf(a),1)
        else if (!actions.some(x=>depends(code,x.actionCode)) || confirm('同时移除所有依赖查看的操作？')) revoke(code,op)
        render()
      }
      label.prepend(check)
      row.append(label)
      if (a && perm.scopeKind!=='NONE') {
        if (managed) row.append(node('span',range(a)))
        else if (a.departmentIds.length || !perm.enabled) row.append(node('span',range(a)+'（仅可保留或撤销）'))
        else {
          const select = node('select','',{'ariaLabel':perm.actionName+'范围'})
          select.add(new Option(op==='VIEW'?'请选择范围':'同查看范围',''))
          for (const key of perm.scopeOptions) select.add(new Option(scopes[key],key))
          select.value=a.scopeType??''
          select.onchange=()=>{a.scopeType=select.value||null;render()}
          row.append(select)
        }
      }
      block.append(row)
    }
    return block
  }))
  if (managed) {
    $('#members').replaceChildren(...roster.data.members.map(m=>node('p',
      m.name+(m.bootstrap?'（初始账号）':'')+' · '+(m.active?'可登录':'不可登录'))))
    $('#hint').textContent='系统托管，成员仅可通过管理员交接入口维护。'
  }
  $('#search').oninput()
}
$('#search').oninput = ()=>{
  for (const d of document.querySelectorAll('details')) d.hidden=!object(d.id).name.includes($('#search').value.trim())
}

function summaryOf(config) {
  const lines = new Map([['组名',config.name],['状态',config.enabled?'启用':'停用']])
  lines.set('API 名称',config.code)
  lines.set('描述',config.description)
  lines.set('对象',config.selected.map(code=>object(code).name).join('、'))
  for (const [key, label] of Object.entries(types)) lines.set(label,labels(key,config.members[key])||'无')
  for (const a of config.actions) lines.set(object(a.objectCode).name+' · '+verbs[a.actionCode],range(a))
  return lines
}
$('#save').onclick = task(async()=>{
  const {selected,...body} = draft
  if (!body.name.trim()) throw Error('请填写组名')
  if (!/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(body.code)) throw Error('API 名称须以字母开头，限字母、数字、下划线')
  for (const a of draft.actions) if (a.actionCode==='VIEW' && !a.scopeType)
    throw Error('请选择「'+object(a.objectCode).name+'」的查看范围')
  const before = summaryOf(original), after = summaryOf(draft)
  const diff = [...new Set([...before.keys(),...after.keys()])].filter(k=>before.get(k)!==after.get(k))
    .map(k=>k+'：'+(before.get(k)||'无')+' → '+(after.get(k)||'无'))
  if (!confirm(['确认保存权限组？',...diff].join('\n'))) return
  const config = {objectCodes:selected, actions:body.actions}
  const onlyPermissions = current && ['name','enabled','description','members'].every(k=>JSON.stringify(original[k])===JSON.stringify(draft[k]))
  const path = current ? root+'/'+current+(onlyPermissions?'/object-permissions':'') : root
  const {data} = await api(path,current?'PUT':'POST',onlyPermissions ? config : {...body,objectCodes:selected})
  original=draft
  groups=await allPages(root)
  await openGroup(data.id)
  message('已保存',true)
})
$('#delete').onclick = task(async()=>{
  if (!confirm('删除「'+original.name+'」及其所有授权？此操作无法撤销。')) return
  await api(root+'/'+current,'DELETE')
  original=draft=undefined
  current=null
  groups=await allPages(root)
  $('#editor').hidden=true
  $('#empty').hidden=false
  renderList()
})

// 单组按对象修改草稿，跨组按版本提交。两种模式都保留已有授权的范围。
$('#batchClose').onclick = ()=>$('#batch').close()
$('#matrix').onclick = task(()=>batchDialog(true))
$('#bulk').onclick = task(()=>batchDialog(false))
async function batchDialog(cross) {
  if (cross && JSON.stringify(original)!==JSON.stringify(draft)) throw Error('请先保存或取消当前编辑')
  const targets = objects.filter(o=>cross || draft.selected.includes(o.code))
  const source = $('#batchObject'), action = $('#batchAction'), op = $('#batchOp'), scope = $('#batchScope')
  const rows = $('#batchRows'), all = $('#batchAll'), apply = $('#apply')
  const eligible = o=>o.permissions.filter(p=>p.enabled && p.supportBatch)
  $('#batchTitle').textContent = cross?'跨组批量授权 / 收回':'批量设置对象操作'
  source.hidden = !cross
  source.replaceChildren(...targets.filter(o=>eligible(o).length).map(o=>new Option(o.name,o.code)))
  if (!source.value) throw Error('没有支持批量操作的对象')
  op.value='GRANT'
  let items
  function draw() {
    const grant=op.value==='GRANT', view=action.value==='VIEW'
    scope.hidden=!(grant && view)
    $('#batchHint').textContent = grant ? (view?'仅为新增的查看权限设置范围，保留已有范围。':'请先授权查看。新增操作默认跟随查看范围。')
      : view?'收回查看会同时移除依赖它的操作。':'收回所选操作，保留查看。'
    all.checked=false
    rows.replaceChildren(...items.map(item=>{
      const label=node('label','')
      const check=node('input','',{type:'checkbox',disabled:item.managed || item.checked===grant || grant && item.locked})
      item.check=check
      label.append(check,node('span',item.name),node('small',item.checked?'已授权 · '+(scopes[item.scopeType]??'同查看范围'):item.locked?'需先授权查看':'未授权'))
      return label
    }))
  }
  async function reload() {
    if (cross) {
      apply.disabled=true
      rows.replaceChildren()
      items = await allPages(root+'/object-permissions/matrix?'+new URLSearchParams({objectCode:source.value,actionCode:action.value}))
      apply.disabled=false
    } else {
      items = targets.filter(o=>eligible(o).some(p=>p.actionCode===action.value)).map(o=>{
        const actions=rules(o.code), a=actions.find(x=>x.actionCode===action.value)
        return {name:o.name,code:o.code,checked:!!a,scopeType:a?.scopeType,
          locked:depends(o.code,action.value)&&!actions.some(x=>x.actionCode==='VIEW')}
      })
    }
    draw()
  }
  async function choose() {
    const perms=(cross?[object(source.value)]:targets).flatMap(eligible)
    action.replaceChildren(...[...new Set(perms.map(p=>p.actionCode))].map(k=>new Option(verbs[k],k)))
    const view=perms.find(p=>p.scopeKind==='VIEW')
    scope.replaceChildren(new Option('请选择查看范围',''),...(view?.scopeOptions??[]).map(k=>new Option(scopes[k],k)))
    await reload()
  }
  source.onchange=task(choose)
  action.onchange=task(reload)
  op.onchange=draw
  all.onchange=()=>items.forEach(i=>{ if (!i.check.disabled) i.check.checked=all.checked })
  apply.onclick=task(async()=>{
    const selected=items.filter(i=>i.check.checked), grant=op.value==='GRANT'
    if (!selected.length || cross && selected.length>100) return alert('请选择可操作项，跨组操作一次最多 100 组。')
    if (!scope.hidden && !scope.value) return alert('请选择查看范围')
    const confirmText=(grant?'授权':'收回')+'「'+verbs[action.value]+'」'+(scope.hidden?'':' · '+scopes[scope.value])
    if (!confirm(confirmText+'？\n'+$('#batchHint').textContent+'\n'+selected.map(i=>i.name).join('、'))) return
    const scopeType=scope.hidden?null:scope.value
    if (cross) {
      $('#batch').close()
      await api(root+'/object-permissions/batch','POST',{operation:op.value,objectCode:source.value,
        actionCodes:[action.value],scopeType,groups:selected.map(({id,version})=>({id,version}))})
      groups=await allPages(root)
      original=draft
      if (current) await openGroup(current)
      else renderList()
      message('已更新 '+selected.length+' 个权限组',true)
    } else {
      for (const {code} of selected) {
        if (grant) draft.actions.push({objectCode:code,actionCode:action.value,scopeType,departmentIds:[]})
        else revoke(code,action.value)
      }
      $('#batch').close()
      render()
    }
  })
  await choose()
  $('#batch').showModal()
}
