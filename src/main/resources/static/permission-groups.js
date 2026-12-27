const $ = selector => document.querySelector(selector)
const root = '/api/org/permission-groups'
const types = {employeeIds:'员工', departmentIds:'部门', roleIds:'角色'}
const verbs = {VIEW:'查看', EDIT:'编辑'}
const scopes = {SELF:'仅本人', DEPARTMENT:'本部门', DEPARTMENT_TREE:'本部门及下级',
  COMPANY:'全企业', CUSTOM:'指定部门', CUSTOM_TREE:'指定部门及下级'}
let token, original, draft, current, etag, groups, objects, options, refreshing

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
  if (method==='PUT' || method==='DELETE') headers['If-Match'] = etag
  const r = await fetch(url,{method, headers, body:JSON.stringify(body)})
  if (r.status===401 && retry) {
    refreshing ??= auth('refresh').finally(() => refreshing=null)
    await refreshing
    return api(url,method,body,false)
  }
  const data = await r.json().catch(()=>null)
  if (r.status===412) throw Error('权限组已变化，请取消当前编辑并重新核对。')
  if (!r.ok) throw Error(data?.detail || (r.status===403 ? '需要超级管理员权限' : '请求失败 '+r.status))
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
  objects = (await api(root+'/objects')).data.map(o=>({...o,id:o.code,disabled:!o.actions.length}))
  groups = await allPages(root)
  options = {
    departmentIds:(await api('/api/org/departments?enabled=true')).data,
    roleIds:(await api('/api/org/roles')).data.filter(r=>r.enabled && !r.builtin),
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
  const rows = groups.filter(g=>g.name.includes($('#filter').value.trim()) &&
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
    for (const ref of data.references) {
      const key = {EMPLOYEE:'employeeIds', ROLE:'roleIds', DEPARTMENT:'departmentIds'}[ref.type]
      if (!options[key].some(x=>x.id===ref.id))
        options[key].push({id:ref.id, name:ref.name, disabled:!ref.active})
    }
  }
  current = id
  original = {name:data?.name??'',enabled:data?.enabled??false,
    members:data?.members??{employeeIds:[],departmentIds:[],roleIds:[]},actions:data?.actions??[],
    selected:[...new Set(data?.actions.map(a=>a.objectCode))]}
  draft = structuredClone(original)
  $('#name').value = draft.name
  $('#enabled').checked = draft.enabled
  $('#title').textContent = draft.name || '新建权限组'
  $('#delete').hidden = !id
  $('#search').value = ''
  $('#empty').hidden = true
  $('#editor').hidden = false
  renderList()
  render()
}
$('#create').onclick = task(()=>openGroup(null))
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
  $('#confirm').onclick = ()=>{
    if (apply([...selected])!==false) { $('dialog').close(); render() }
  }
  $('dialog').showModal()
}
$('#close').onclick = ()=>$('dialog').close()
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
const range = a=>a ? (scopes[a.scopeType]||'请选择范围')+' '+labels('departmentIds',a.departmentIds) : '未授权'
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
  $('#actions').replaceChildren(...draft.selected.map(code=>{
    const target = object(code), actions = rules(code), view = actions.find(a=>a.actionCode==='VIEW')
    const block = node('details','',{id:code,open:opened.has(code)||!actions.length})
    const summary = node('summary',target.name)
    summary.append(node('span', actions.map(a=>verbs[a.actionCode]).join('、')+'　查看范围 · '+range(view)))
    block.append(summary)
    for (const op of target.actions) {
      const a = actions.find(x=>x.actionCode===op)
      const row = node('div','',{className:'row'})
      const label = node('label',verbs[op])
      const check = node('input','',{type:'checkbox',checked:!!a,disabled:op!=='VIEW'&&!view})
      check.onchange = ()=>{
        if (!a) draft.actions.push({objectCode:code,actionCode:op,scopeType:'',departmentIds:[]})
        else if (op!=='VIEW') draft.actions.splice(draft.actions.indexOf(a),1)
        else if (actions.length===1 || confirm('同时移除该对象的其他操作？'))
          draft.actions=draft.actions.filter(x=>x.objectCode!==code)
        render()
      }
      label.prepend(check)
      row.append(label)
      if (a) {
        const select = node('select','')
        select.add(new Option('请选择范围',''))
        for (const [k,v] of Object.entries(scopes)) select.add(new Option(v,k))
        select.value=a.scopeType
        select.onchange=()=>{a.scopeType=select.value;a.departmentIds=[];render()}
        row.append(select)
        if (a.scopeType.startsWith('CUSTOM')) row.append(button(labels('departmentIds',a.departmentIds)||'选择范围部门',
          ()=>pick('指定记录所属部门',options.departmentIds,a.departmentIds,ids=>a.departmentIds=ids)))
        if (op!=='VIEW' && view?.scopeType) row.append(button('复制查看范围',()=>{
          a.scopeType=view.scopeType
          a.departmentIds=[...view.departmentIds]
          render()
        }))
      }
      block.append(row)
    }
    return block
  }))
  $('#search').oninput()
}
$('#search').oninput = ()=>{
  for (const d of document.querySelectorAll('details')) d.hidden=!object(d.id).name.includes($('#search').value.trim())
}

function summaryOf(config) {
  const lines = new Map([['组名',config.name],['状态',config.enabled?'启用':'停用']])
  for (const [key, label] of Object.entries(types)) lines.set(label,labels(key,config.members[key])||'无')
  for (const a of config.actions) lines.set(object(a.objectCode).name+' · '+verbs[a.actionCode],range(a))
  return lines
}
$('#save').onclick = task(async()=>{
  const {selected,...body} = draft
  if (!body.name.trim()) throw Error('请填写组名')
  for (const code of selected) {
    if (!rules(code).length || rules(code).some(a=>!a.scopeType || (a.scopeType.startsWith('CUSTOM')&&!a.departmentIds.length)))
      throw Error('请完善「'+object(code).name+'」的操作及范围')
  }
  const before = summaryOf(original), after = summaryOf(draft)
  const diff = [...new Set([...before.keys(),...after.keys()])].filter(k=>before.get(k)!==after.get(k))
    .map(k=>k+'：'+(before.get(k)||'无')+' → '+(after.get(k)||'无'))
  if (!confirm(['确认保存权限组？',...diff].join('\n'))) return
  const {data} = await api(current?root+'/'+current:root,current?'PUT':'POST',body)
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
