'use strict';

const $ = (selector, root = document) => root.querySelector(selector);
const escapeHtml = (value) => String(value ?? '').replace(/[&<>"']/g, (char) => ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
})[char]);
const money = (cents) => '¥' + ((Number(cents) || 0) / 100).toFixed(2);
const time = (value) => {
  if (!value) return '—';
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? String(value) : parsed.toLocaleString('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false
  });
};
const sections = {
  overview: ['工作概览', '查看当前业务数据和待处理事项。'],
  orders: ['订单管理', '登记真实业务订单，查询会员订单并更新处理状态。'],
  members: ['会员与余额', '查询会员账户余额，登记线下收款入账。'],
  refunds: ['退款审核', '核对金额并处理会员提交的退款申请。'],
  payments: ['微信退款', '管理原交易收款配置、已核验充值单及微信退款进度。'],
  complaints: ['投诉工单', '查看投诉详情、图片证据并回复会员。'],
  content: ['内容管理', '维护用户端的系统公告、常见问题、协议和规则。'],
  settings: ['客服设置', '更新用户服务中心展示的联系电话和服务时段。']
};
const paths = {
  overview: '<rect x="3" y="3" width="7" height="7" rx="1.3"/><rect x="14" y="3" width="7" height="7" rx="1.3"/><rect x="3" y="14" width="7" height="7" rx="1.3"/><rect x="14" y="14" width="7" height="7" rx="1.3"/>',
  orders: '<path d="M6 3h12v18l-3-2-3 2-3-2-3 2zM9 8h6M9 12h6"/>',
  members: '<circle cx="9" cy="8" r="3.2"/><path d="M3 20v-2a6 6 0 0 1 12 0v2M16 5a3.2 3.2 0 0 1 0 6M21 20v-2a6 6 0 0 0-4-5"/>',
  refunds: '<path d="M8 6H4v-4M4 6a9 9 0 1 1-1 10M9 8l3 4 3-4M9 13h6M12 13v4"/>',
  payments: '<rect x="2" y="4" width="20" height="16" rx="3"/><path d="M2 9h20M6 15h4"/>',
  complaints: '<path d="M21 14a3 3 0 0 1-3 3H9l-5 4v-4a2 2 0 0 1-2-2V6a3 3 0 0 1 3-3h13a3 3 0 0 1 3 3zM7 8h9M7 12h6"/>',
  content: '<path d="M5 3h10l4 4v14H5zM14 3v5h5M8 12h8M8 16h6"/>',
  settings: '<path d="M4 7h7m4 0h5M4 17h2m4 0h10"/><circle cx="13" cy="7" r="2"/><circle cx="8" cy="17" r="2"/>'
};
const icon = (key) => '<svg viewBox="0 0 24 24" aria-hidden="true">' + paths[key] + '</svg>';
const labels = {
  active: ['进行中', 'warn'], completed: ['已完成', 'good'], pending: ['待审核', 'warn'],
  approved: ['待线下打款', 'warn'], offline_paid: ['已登记线下付款', 'good'], legacy_approved:['历史审核记录',''], cancelled:['已取消',''], rejected: ['已驳回', 'bad'], open: ['待回复', 'warn'],
  processing: ['微信处理中', 'warn'], success: ['微信退款成功', 'good'], closed: ['退款已关闭', 'bad'],
  abnormal: ['退款异常', 'bad'], partial: ['部分已退', 'warn'],
  resolved: ['已回复', 'good'], free: ['空闲', 'good'], busy: ['占用', 'warn'], disabled: ['停用', '']
};
const statusTag = (status) => {
  const [name, tone] = labels[status] || [status || '—', ''];
  return '<span class="pill ' + tone + '">' + escapeHtml(name) + '</span>';
};
const action = (label, name, id = '', classes = 'row-link') => '<button type="button" class="' + classes +
  '" data-action="' + name + '" data-id="' + escapeHtml(id) + '">' + escapeHtml(label) + '</button>';
const empty = (message) => '<p class="empty">' + escapeHtml(message) + '</p>';
const panel = (title, tools, body) => '<section class="panel"><header class="panel-head"><h2>' +
  escapeHtml(title) + '</h2><div class="tools">' + tools + '</div></header>' + body + '</section>';
const table = (headers, rows, message) => !rows.length ? empty(message) :
  '<div class="table-scroll"><table><thead><tr>' + headers.map((title) => '<th scope="col">' +
  escapeHtml(title) + '</th>').join('') + '</tr></thead><tbody>' + rows.map((cells) => '<tr>' +
  cells.map((cell) => '<td>' + cell + '</td>').join('') + '</tr>').join('') + '</tbody></table></div>';
const lineBreakText = (text) => '<div class="wrap">' + escapeHtml(text || '—') + '</div>';
const filters = {};
let state = null;
let paymentState = null;
let view = 'overview';
let contentTab = 'notice';
let activeSubmit = null;
let mutating = false;
let refreshVersion = 0;
let toastTimer;

async function api(path, payload) {
  const response = await fetch(path, {
    method: payload === undefined ? 'GET' : 'POST',
    credentials: 'same-origin', cache: 'no-store', headers: payload === undefined ? {} : {'Content-Type': 'application/json'},
    body: payload === undefined ? undefined : JSON.stringify(payload)
  });
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(data.error || '请求失败，请刷新后重试。');
    error.status = response.status;
    throw error;
  }
  return data;
}

function notify(message) {
  clearTimeout(toastTimer);
  $('#toast').textContent = message;
  $('#toast').hidden = false;
  toastTimer = setTimeout(() => { $('#toast').hidden = true; }, 3200);
}

function showLogin(message = '') {
  state = null;
  paymentState = null;
  refreshVersion++;
  if ($('#editor').open) $('#editor').close();
  $('#app').hidden = true;
  $('#startup').hidden = true;
  $('#sign-in').hidden = false;
  $('#login-error').textContent = message;
  $('#login-form').reset();
  $('#login-name').focus();
}

function setDrawer(open) {
  $('#sidebar').classList.toggle('open', open);
  $('#nav-scrim').hidden = !open;
  $('#menu-button').setAttribute('aria-expanded', String(open));
}

function navigate(name) {
  view = Object.hasOwn(sections, name) ? name : 'overview';
  const [title, caption] = sections[view];
  $('#page-title').textContent = $('#section-name').textContent = title;
  $('#page-caption').textContent = caption;
  document.title = title + ' · 储物柜运营管理';
  $('#nav').innerHTML = Object.entries(sections).map(([key, [label]]) => '<button class="nav-item' +
    (key === view ? ' active' : '') + '" type="button" data-view="' + key + '"' +
    (key === view ? ' aria-current="page"' : '') + '>' + icon(key) + escapeHtml(label) + '</button>').join('');
  setDrawer(false);
  render();
  if (view === 'payments' && state) refresh();
}

function go(viewName) {
  if (location.hash === '#' + viewName) navigate(viewName);
  else location.hash = viewName;
}

async function refresh() {
  const version = ++refreshVersion;
  const button = $('#refresh');
  button.disabled = true;
  $('#state-error').hidden = true;
  try {
    const result = await api('/api/admin/state');
    if (version !== refreshVersion) return;
    state = result;
    if (view === 'payments') {
      const [latest,config] = await Promise.all([api('/api/admin/payments'),api('/api/admin/payments/config')]);
      if (version !== refreshVersion) return;
      paymentState = {...latest, editableProfiles: config.profiles};
    }
    render();
  } catch (error) {
    if (version !== refreshVersion) return;
    if (error.status === 401 || error.status === 403) return showLogin('请使用管理员账号重新登录。');
    $('#state-error').textContent = error.message + ' 可点击「刷新数据」重试。';
    $('#state-error').hidden = false;
    if (!state) $('#screen').replaceChildren();
  } finally {
    button.disabled = false;
  }
}

async function enter(account) {
  if (!account || account.role !== 'admin') return showLogin(account?.id ? '请使用管理员账号登录。' : '');
  $('#startup').hidden = true;
  $('#sign-in').hidden = true;
  $('#app').hidden = false;
  $('#identity-name').textContent = account.name;
  $('.avatar').textContent = account.name?.slice(0, 1) || '管';
  navigate(location.hash.slice(1));
  await refresh();
}

$('#login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const values = new FormData(form);
  const button = $('button[type=submit]', form);
  button.disabled = true;
  $('#login-error').textContent = '';
  try {
    await api('/api/login', {name: values.get('name').trim(), password: values.get('password')});
    await enter(await api('/api/me'));
  } catch (error) { $('#login-error').textContent = error.message; }
  finally { button.disabled = false; }
});
$('#logout').addEventListener('click', async () => {
  try { await api('/api/logout', {}); showLogin(); }
  catch (error) { notify(error.message); }
});
$('#menu-button').addEventListener('click', () => setDrawer(!$('#sidebar').classList.contains('open')));
$('#nav-scrim').addEventListener('click', () => setDrawer(false));
$('#nav').addEventListener('click', (event) => { const button = event.target.closest('[data-view]'); if (button) go(button.dataset.view); });
window.addEventListener('hashchange', () => { if (!$('#app').hidden) navigate(location.hash.slice(1)); });
document.addEventListener('keydown', (event) => { if (event.key === 'Escape' && $('#sidebar').classList.contains('open')) setDrawer(false); });
$('#refresh').addEventListener('click', refresh);

function overview() {
  const cards = [['会员总数', 'users', 'members'], ['进行中订单', 'active_orders', 'orders'],
    ['待审核退款', 'pending_refunds', 'refunds'], ['待回复投诉', 'open_complaints', 'complaints']];
  const metrics = '<div class="metrics">' + cards.map(([label, key, glyph]) =>
    '<article class="metric"><div><p>' + label + '</p><strong>' + escapeHtml(state.stats[key] ?? 0) +
    '</strong></div><span class="metric-icon">' + icon(glyph) + '</span></article>').join('') + '</div>';
  const pending = state.refunds.filter((r) => r.status === 'pending').slice(0, 4);
  const open = state.complaints.filter((r) => r.status === 'open').slice(0, 4);
  return metrics + panel('待审核退款', action('查看全部 →', 'navigate', 'refunds'), refundRows(pending, '当前没有待审核的退款')) +
    panel('待回复投诉', action('查看全部 →', 'navigate', 'complaints'), complaintRows(open, '当前没有待回复的投诉'));
}
function controls(searchLabel, statuses = []) {
  const filter = filters[view] || {};
  return '<div class="controls"><input type="search" aria-label="' + escapeHtml(searchLabel) + '" placeholder="' +
    escapeHtml(searchLabel) + '" id="search-filter" value="' + escapeHtml(filter.q || '') + '">' +
    (statuses.length ? '<select aria-label="筛选状态" id="status-filter"><option value="">全部状态</option>' +
    statuses.map((s) => '<option value="' + s + '"' + (filter.status === s ? ' selected' : '') + '>' +
    labels[s][0] + '</option>').join('') + '</select>' : '') + '</div>';
}
function filtered(list, fields) {
  const {q = '', status = ''} = filters[view] || {};
  const term = q.trim().toLowerCase();
  return list.filter((row) => (!status || row.status === status) &&
    fields.some((key) => String(row[key] ?? '').toLowerCase().includes(term)));
}
function orders() {
  const rows = filtered(state.orders, ['id','out_order_no','user_name','cabinet','slot','note']).map(o => [
    escapeHtml(o.out_order_no || o.id),escapeHtml(o.user_name),escapeHtml(o.cabinet || '—'),escapeHtml(o.slot || '—'),
    statusTag(o.status),money(o.amount_cents),escapeHtml(time(o.started_at)),escapeHtml(time(o.ended_at)),
    '<span class="row-actions">'+action('详情','order-detail',o.id)+
    (o.status==='active' && o.source==='merchant' ? action('完成','order-complete',o.id)+action('取消','order-cancel',o.id) : '')+'</span>'
  ]);
  return panel('订单列表',action('登记订单','order-new','','primary')+controls('搜索订单号、会员或地点',['active','completed','cancelled']),
      table(['商户订单号','会员','服务地点','柜号','状态','金额','下单时间','结束时间','操作'],rows,'没有符合条件的订单'));
}
function newOrder() {
  const members=state.users.filter(u=>!u.demo && u.role!=='admin');
  if (!members.length) { dialog({title:'登记订单',body:'请先让会员登录或注册账号，取得会员编号后登记。'}); return; }
  const accountChoices='<label>会员<select name="user_id" required><option value="">选择订单所属会员</option>'+
    members.map(u=>'<option value="'+escapeHtml(u.id)+'">'+escapeHtml(u.name)+' · ID '+escapeHtml(u.id)+'</option>').join('')+'</select></label>';
  const stamp=new Date();stamp.setMinutes(stamp.getMinutes()-stamp.getTimezoneOffset());
  dialog({title:'登记业务订单',saveLabel:'登记订单',body:accountChoices+
    field('商户订单号','out_order_no','',{max:100})+field('订单金额（元）','amount','',{type:'number',min:0,step:'0.01'})+
    field('下单时间','started_at',stamp.toISOString().slice(0,16),{type:'datetime-local'})+
    '<label>订单状态<select name="status"><option value="active">进行中</option><option value="completed">已完成</option><option value="cancelled">已取消</option></select></label>'+
    '<div id="order-end-field" hidden>'+field('结束时间','ended_at','',{type:'datetime-local',required:false})+'</div>'+
    field('服务地点（选填）','site_name','',{max:160,required:false})+field('柜号（选填）','box_label','',{max:80,required:false})+
    field('备注（用户可见，选填）','note','',{max:1000,multiline:true,required:false})+
    '<p class="hint">请按原始业务单据登记。此操作只写入订单记录。</p>',
    onSubmit:v=>{
      const payload={user_id:Number(v.user_id),out_order_no:plain(v.out_order_no,'商户订单号'),amount_cents:toCents(v.amount,true),
        status:v.status,started_at:new Date(v.started_at).toISOString(),site_name:v.site_name.trim(),box_label:v.box_label.trim(),note:v.note.trim()};
      if(v.status!=='active' && v.ended_at) {
        payload.ended_at=new Date(v.ended_at).toISOString();
        if(payload.ended_at<payload.started_at) throw new Error('结束时间应晚于或等于下单时间。');
      }
      return api('/api/admin/orders',payload);
    }
  });
  $('#editor [name=status]').addEventListener('change', event=>{ $('#order-end-field').hidden=event.target.value==='active'; });
}
function showOrder(id,status) {
  const order=byId(state.orders,id); if (!order) return;
  const data=summary([['商户订单号',order.out_order_no||order.id],['记录编号',order.id],['会员',order.user_name],
    ['地点',order.cabinet||'—'],['柜号',order.slot||'—'],['订单金额',money(order.amount_cents)],['来源',order.source==='merchant'?'商户登记':'历史记录'],
    ['当前状态',labels[order.status]?.[0]],['下单时间',time(order.started_at)],['结束时间',time(order.ended_at)],['备注',order.note||'—']]);
  if(!status) return dialog({title:'订单详情',body:data});
  dialog({title:'变更订单状态',saveLabel:'标记'+labels[status][0],body:data+'<p>确认将本订单标记为'+labels[status][0]+'？</p>',
    onSubmit:()=>api('/api/admin/orders/'+encodeURIComponent(id)+'/status',{status})});
}
function members() {
  const rows = filtered(state.users, ['id','name']).map((u) => [
    escapeHtml(u.id), escapeHtml(u.name), money(u.balance_cents), u.demo ? '历史只读账户' : '正式会员', u.demo || u.wechat ? '—' : action('登记余额', 'credit', u.id)
  ]);
  return panel('会员列表', controls('搜索会员或编号'), table(['会员编号','会员','可用余额','账户类型','操作'], rows, '没有符合条件的会员'));
}
function historicalRefund(item) {
  return state.users.some(u => u.name===item.user_name && u.demo);
}
function refundState(item) {
  return item.status==='approved' && historicalRefund(item) ? 'legacy_approved' : item.status;
}
function refundRows(list, message) {
  return table(['申请编号','会员','退款金额','退款渠道','申请时间','审核状态','操作'], list.map((r) => [
    escapeHtml(r.id), escapeHtml(r.user_name), money(r.amount_cents), r.channel === 'wechat' ? '微信原路退款' : '线下结算', escapeHtml(time(r.created_at)), statusTag(refundState(r)),
    action(historicalRefund(r) ? '查看详情' : r.status === 'pending' ? '审核申请' : r.status==='approved' && r.channel!=='wechat' ? '登记线下打款' : '查看详情', 'refund', r.id)
  ]), message);
}
function refunds() {
  return panel('退款申请', controls('搜索申请编号或会员', ['pending','approved','offline_paid','rejected','processing','success','closed','abnormal','partial']),
    refundRows(filtered(state.refunds, ['id','user_name']), '没有符合条件的退款申请'));
}
function complaintRows(list, message) {
  return table(['工单号','会员','关联订单','投诉内容','提交时间','状态','操作'], list.map((c) => [
    escapeHtml(c.id), escapeHtml(c.user_name), escapeHtml(c.order_id || '—'), lineBreakText(c.body),
    escapeHtml(time(c.created_at)), statusTag(c.status), action(c.status === 'open' ? '处理工单' : '查看详情', 'complaint', c.id)
  ]), message);
}
function complaints() {
  return panel('投诉列表', controls('搜索会员、工单或订单', ['open','resolved']),
    complaintRows(filtered(state.complaints, ['id','user_name','order_id','body','phone']), '没有符合条件的投诉'));
}
const contentTabs = {notice: '系统公告', faq: '常见问题', pages: '协议与规则'};
const pageNames = {privacy: '隐私政策', terms: '服务协议', refund: '退款规则'};
function entry(title, body, status, editButton) {
  return '<article class="entry"><div><h3>' + escapeHtml(title) + '</h3><p class="excerpt">' + escapeHtml(body) +
    '</p></div><div class="tools">' + status + editButton + '</div></article>';
}
function content() {
  const tabs = '<div class="tabs" aria-label="内容类别">' + Object.entries(contentTabs).map(([key,label]) =>
    '<button type="button" class="tab' + (contentTab === key ? ' active' : '') + '" aria-pressed="' + (contentTab === key) +
    '" data-action="content-tab" data-id="' + key + '">' + label + '</button>').join('') + '</div>';
  if (contentTab === 'pages') {
    return tabs + panel('协议与规则', '', Object.entries(pageNames).map(([key, fallback]) => {
      const item = state.pages[key] || {};
      return entry(item.title || fallback, item.body || '尚未设置', '', action('编辑', 'edit-page', key));
    }).join(''));
  }
  const rows = (contentTab === 'faq' ? state.faqs : state.notices).map((r) => entry(r.title, r.body,
    '<span class="pill ' + (r.published ? 'good' : '') + '">' + (r.published ? '已发布' : '草稿') + '</span>',
    action('编辑', 'edit-content', r.id)));
  return tabs + panel(contentTabs[contentTab], action(contentTab === 'faq' ? '新增问题' : '新增公告','new-content','','primary'),
    rows.length ? rows.join('') : empty('暂无内容'));
}
function settings() {
  return panel('客服信息', action('编辑客服信息','settings','','button'),
    '<dl class="settings"><div><dt>客服电话</dt><dd>' + escapeHtml(state.settings.service_phone || '—') +
    '</dd></div><div><dt>服务时间</dt><dd>' + escapeHtml(state.settings.service_hours || '—') + '</dd></div></dl>');
}
function paymentMode(profile) {
  return profile.sub_mchid || ['partner','service_provider','service','sp'].includes(String(profile.mode).toLowerCase()) ? '服务商' : '普通商户';
}
function payments() {
  if (!paymentState) return empty('正在读取收款配置和微信退款记录…');
  const {profiles,active_profile,receipts,refunds} = paymentState;
  const rows = profiles.map((p) => [
    escapeHtml(p.label || p.key), paymentMode(p), escapeHtml(p.mchid || '—'), escapeHtml(p.sub_mchid || '—'),
    p.configured ? '<span class="pill good">已配置</span>' : '<span class="pill warn">待配置</span>',
    p.key === active_profile ? '<strong>当前默认</strong>' : p.configured ? action('设为默认','payment-profile',p.key) : '—',
    action('编辑配置','payment-edit',p.key)
  ]);
  const receiptRows = receipts.map((r) => [escapeHtml(r.out_trade_no),escapeHtml(r.user_name),escapeHtml(r.profile_key),money(r.total_cents),money(r.available_cents)]);
  const refundRows = refunds.map((r) => [
    escapeHtml(r.id),escapeHtml(r.user_name),escapeHtml(r.profile_key || '见原单'),money(r.amount_cents),statusTag(r.status),
    lineBreakText([r.note,r.last_error].filter(Boolean).join(' · ')),['processing','abnormal'].includes(r.status) ? action('查询微信状态','payment-sync',r.id) : '—'
  ]);
  const eligible = profiles.some(p => p.configured);
  const createActions = action('添加普通商户','payment-new','direct','button')+action('添加服务商','payment-new','partner','primary');
  return panel('收款配置',createActions,table(['名称','模式','商户号','子商户号','凭据','新充值单默认配置','操作'],rows,'尚未设置收款配置')) +
    panel('已核验钱包充值单',eligible ? action('核验充值单','payment-receipt','','primary') : '',
      table(['商户订单号','会员','收款配置','实付金额','剩余可退'],receiptRows,eligible ? '暂无已核验的充值单' : '配置商户凭据后可核验钱包充值单')) +
    panel('微信退款记录','',table(['退款编号','会员','原单配置','申请金额','微信进度','备注','操作'],refundRows,'暂无微信退款记录'));
}
function editPaymentConfig(mode, existingKey) {
  const profile = existingKey ? paymentState.editableProfiles.find(p => p.key === existingKey) : {};
  if (!profile) { notify('配置已更新，请刷新后重试'); return; }
  const partner = (profile.mode || mode) === 'partner';
  const textField = (label,name,placeholder) => field(label,name,profile[name] || '',{required:false,placeholder});
  const keyField = existingKey ? summary([['配置标识',existingKey]]) :
    field('配置标识','key','',{max:48,placeholder:'字母、数字、下划线或短横线'});
  dialog({
    title:(existingKey?'编辑':'添加')+(partner?'服务商':'普通商户')+'配置',saveLabel:'保存配置',
    body:keyField+field('配置名称','label',profile.label || '',{max:100,placeholder:'用于在后台区分收款配置'})+
      textField(partner?'服务商商户号':'商户号','mchid')+textField(partner?'服务商 AppID':'小程序 AppID','appid')+
      (partner ? textField('子商户号','subMchid')+textField('子商户小程序 AppID','subAppid') : '')+
      textField('商户证书序列号','merchantSerial')+
      textField('商户私钥文件','privateKeyFile','certs/merchant_private_key.pem')+
      textField('微信支付公钥 ID','publicKeyId','PUB_KEY_ID_…')+
      textField('微信支付公钥文件','publicKeyFile','certs/wechatpay_public_key.pem')+
      textField('回调 HTTPS 基础地址','notifyBase','https://pay.example.com')+
      '<label>APIv3 密钥<input name="apiV3Key" type="password" autocomplete="new-password" maxlength="32" placeholder="'+
        (profile.hasApiV3Key ? '已设置，留空沿用原密钥' : '32 字节，草案可留空')+'"></label>'+
      '<p class="hint">凭据可稍后补齐。PEM 文件填写服务器中的相对路径，使用过的商户身份须与原交易一致。</p>',
    onSubmit:async v => {
      const payload = {key:existingKey || plain(v.key,'配置标识'),label:plain(v.label,'配置名称'),mode:partner?'partner':'direct'};
      if (!existingKey && paymentState.editableProfiles.some(p => p.key === payload.key))
        throw new Error('此配置标识已存在，可返回列表编辑原配置。');
      payload.create_only = !existingKey;
      for (const name of ['mchid','appid','subMchid','subAppid','merchantSerial','privateKeyFile','publicKeyId','publicKeyFile','notifyBase']) {
        payload[name] = (v[name] || '').trim();
      }
      if (v.apiV3Key && !/^[\x21-\x7e]{32}$/.test(v.apiV3Key)) throw new Error('APIv3 密钥应为 32 位可见 ASCII 字符');
      payload.apiV3Key = v.apiV3Key || '';
      await api('/api/admin/payments/config',payload);
    }
  });
}
function setPaymentProfile(key) {
  const profile = paymentState?.profiles.find(p => p.key === key && p.configured);
  if (!profile) return;
  dialog({title:'更换默认收款配置',saveLabel:'设为默认',
    body:summary([['收款配置',profile.label || profile.key],['模式',paymentMode(profile)]]) +
      '<p class="hint">新的充值单将默认使用此配置。已核验充值单退款时沿用原交易配置。</p>',
    onSubmit:() => api('/api/admin/payments/profile',{profile_key:key})});
}
function verifyReceipt() {
  const profiles = paymentState.profiles.filter(p => p.configured);
  if (!profiles.length) return;
  const options = profiles.map(p => '<option value="'+escapeHtml(p.key)+'"'+(p.key===paymentState.active_profile ? ' selected':'')+'>'+
    escapeHtml((p.label || p.key)+' · '+paymentMode(p))+'</option>').join('');
  dialog({title:'核验微信钱包充值单',saveLabel:'查询原单并入账',body:
    '<label>原交易收款配置<select name="profile_key" required>'+options+'</select></label>'+
    field('钱包所属会员编号','user_id','',{type:'number',min:1,step:1})+
    field('商户订单号','out_trade_no','',{max:32})+
    '<label class="check"><input type="checkbox" name="confirmed" required>我已核实这是该会员的钱包充值单，寄存消费单不可用于充值。</label>'+
    '<p class="hint">系统将向微信核验原单付款状态、付款人及金额，通过后登记充值到账。</p>',
    onSubmit:v=>api('/api/admin/payments/receipts',{user_id:Number(v.user_id),profile_key:v.profile_key,out_trade_no:plain(v.out_trade_no,'商户订单号')})});
}
function syncRefund(id) {
  const item=byId(paymentState.refunds,id);
  if (!item) return;
  dialog({title:'查询微信退款状态',saveLabel:'查询并更新',body:
    summary([['退款编号',item.id],['金额',money(item.amount_cents)],['当前状态',labels[item.status]?.[0] || item.status]])+
    '<p class="hint">系统将按原交易的商户配置查询微信处理结果。</p>',
    onSubmit:()=>api('/api/admin/payments/refunds/'+encodeURIComponent(id)+'/sync',{})});
}
function render() {
  if (!state) { $('#screen').innerHTML = empty('正在读取业务数据…'); return; }
  $('#screen').innerHTML = ({overview, orders, members, refunds, payments, complaints, content, settings})[view]();
}
$('#screen').addEventListener('input', (event) => {
  if (event.isComposing) return;
  if (event.target.id !== 'search-filter' && event.target.id !== 'status-filter') return;
  const source = event.target;
  filters[view] = {q: $('#search-filter')?.value || '', status: $('#status-filter')?.value || ''};
  const caret = source.selectionStart;
  render();
  const fresh = $('#' + source.id);
  fresh.focus();
  if (source.type === 'search' && caret !== null) fresh.setSelectionRange(caret, caret);
});

function field(label, name, value = '', options = {}) {
  const {type = 'text', max, min, step, placeholder, required = true, multiline = false} = options;
  const attrs = ' name="' + name + '"' + (required ? ' required' : '') +
    (max === undefined ? '' : (type === 'number' ? ' max="' : ' maxlength="') + max + '"') +
    (min === undefined ? '' : ' min="' + min + '"') + (step === undefined ? '' : ' step="' + step + '"') +
    (placeholder ? ' placeholder="' + escapeHtml(placeholder) + '"' : '');
  return '<label>' + escapeHtml(label) + (multiline ?
    '<textarea' + attrs + '>' + escapeHtml(value) + '</textarea>' :
    '<input type="' + type + '"' + attrs + ' value="' + escapeHtml(value) + '">') + '</label>';
}
const summary = (entries) => '<dl class="summary">' + entries.map(([label,value]) =>
  '<dt>' + escapeHtml(label) + '</dt><dd>' + escapeHtml(value ?? '—') + '</dd>').join('') + '</dl>';
function dialog({title, body, saveLabel, onSubmit}) {
  $('#dialog-title').textContent = title;
  $('#dialog-body').innerHTML = '<div class="fields">' + body + '</div>';
  $('#dialog-error').textContent = '';
  $('#dialog-submit').textContent = saveLabel || '保存';
  $('#dialog-submit').hidden = !onSubmit;
  $('#cancel-dialog').textContent = onSubmit ? '取消' : '关闭';
  activeSubmit = onSubmit;
  $('#editor').showModal();
}
function closeDialog() { if (!mutating) $('#editor').close(); }
$('#close-dialog').addEventListener('click', closeDialog);
$('#cancel-dialog').addEventListener('click', closeDialog);
$('#editor').addEventListener('close', () => {
  const apiKey = $('#editor input[name="apiV3Key"]');
  if (apiKey) apiKey.value = '';
});
$('#editor').addEventListener('cancel', (event) => { if (mutating) event.preventDefault(); });
$('#editor-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  if (!activeSubmit || mutating) return;
  const values = Object.fromEntries(new FormData(event.currentTarget));
  mutating = true;
  $('#dialog-error').textContent = '';
  $('#dialog-submit').disabled = true;
  try {
    await activeSubmit(values);
    $('#editor').close();
    notify('已保存');
    await refresh();
  } catch (error) {
    if (error.status === 401 || error.status === 403) showLogin('登录已失效，请重新登录。');
    else $('#dialog-error').textContent = error.message;
  } finally {
    mutating = false;
    $('#dialog-submit').disabled = false;
  }
});

const byId = (rows, id) => rows.find((r) => String(r.id) === String(id));
const plain = (value, label) => {
  const text = String(value ?? '').trim();
  if (!text) throw new Error('请填写' + label);
  return text;
};
function toCents(value, allowZero = false) {
  const raw = String(value).trim();
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) throw new Error('金额最多保留两位小数。');
  const [integer, fraction = ''] = raw.split('.');
  const cents = Number(integer) * 100 + Number(fraction.padEnd(2, '0'));
  if (!Number.isSafeInteger(cents) || cents < (allowZero ? 0 : 1)) throw new Error('请输入有效金额。');
  return cents;
}
function credit(id) {
  const member = byId(state.users, id);
  if (!member) return;
  const requestId = globalThis.crypto.randomUUID ? crypto.randomUUID() :
    Array.from(crypto.getRandomValues(new Uint32Array(4)), (n) => n.toString(16).padStart(8, '0')).join('');
  dialog({
    title: '登记会员余额', saveLabel: '确认入账',
    body: summary([['会员',member.name],['可用余额',money(member.balance_cents)]]) +
      field('入账金额（元）','amount','',{type:'number',min:'0.01',step:'0.01'}) +
      field('入账原因','note','',{max:200,placeholder:'填写线下收款凭据或入账事由'}) +
      '<p class="hint">提交后金额计入该会员的钱包，并生成交易明细。</p>',
    onSubmit: (v) => api('/api/admin/credits', {
      user_id:member.id, amount_cents:toCents(v.amount), note:plain(v.note,'入账原因'), request_id:requestId
    })
  });
}
function reviewRefund(id) {
  const item = byId(state.refunds,id);
  if (!item) return;
  const details = summary([['申请编号',item.id],['会员',item.user_name],['金额',money(item.amount_cents)],
    ['申请时间',time(item.created_at)],['状态',labels[refundState(item)]?.[0] || item.status],['备注',item.note || '—'],['付款凭据号',item.settlement_reference || '—']]);
  if (historicalRefund(item)) return dialog({title:'历史退款详情',body:details});
  if (item.status === 'approved' && item.channel !== 'wechat') {
    return dialog({title:'登记线下打款',saveLabel:'确认登记已付款',body:details+
      field('实际付款凭据号','reference','',{max:100})+'<p class="hint">请在核对实际付款凭据后登记。系统只记录付款结果。</p>',
      onSubmit:v=>api('/api/admin/refunds/'+encodeURIComponent(id)+'/settle',{reference:plain(v.reference,'付款凭据号')})});
  }
  if (item.status !== 'pending') return dialog({title:'退款详情',body:details});
  dialog({
    title:'审核退款申请',saveLabel:'提交审核',
    body:details + '<label>审核决定<select name="decision" required><option value="">请选择</option>' +
      '<option value="approved">批准退款</option><option value="rejected">驳回申请</option></select></label>' +
      field('审核备注','note','',{multiline:true,max:500,required:false}) +
      (item.channel === 'wechat' ? '<p class="hint">批准后将向微信发起真实原路退款。处理进度可在「微信退款」查看。</p>' :
       '<p class="hint">批准后转入待线下打款，实际付款后须登记付款凭据号。</p>'),
    onSubmit:(v) => api('/api/admin/refunds/' + encodeURIComponent(id), {decision:v.decision,note:v.note.trim()})
  });
}
function safeAttachment(path) {
  try {
    const url = new URL(path, location.origin);
    return url.origin === location.origin && ['http:', 'https:'].includes(url.protocol) ? url.href : null;
  } catch { return null; }
}
function reviewComplaint(id) {
  const item = byId(state.complaints,id);
  if (!item) return;
  const urls = (item.images || []).filter((path) => typeof path === 'string' && path.trim()).map(safeAttachment).filter(Boolean);
  const details = summary([['工单号',item.id],['会员',item.user_name],['联系电话',item.phone],
    ['关联订单',item.order_id || '—'],['提交时间',time(item.created_at)],['投诉内容',item.body]]) +
    (urls.length ? '<div><h3>图片证据</h3><div class="attachments">' + urls.map((url,i) => '<a href="' +
    escapeHtml(url) + '" target="_blank" rel="noopener"><img loading="lazy" alt="查看证据图片 ' + (i+1) +
    '" src="' + escapeHtml(url) + '"></a>').join('') + '</div></div>' : '<p class="hint">未附图片证据。</p>');
  if (item.status !== 'open') return dialog({title:'工单详情',body:details + summary([['处理回复',item.reply || '—']])});
  dialog({
    title:'处理投诉工单',saveLabel:'提交回复',body:details + field('回复会员','reply','',{multiline:true,max:1000}),
    onSubmit:(v) => api('/api/admin/complaints/' + encodeURIComponent(id), {reply:plain(v.reply,'回复内容')})
  });
}
function editContent(kind, id) {
  const isList = kind === 'notice' || kind === 'faq';
  const item = isList ? (id ? byId(kind === 'faq' ? state.faqs : state.notices, id) : {}) : (state.pages[kind] || {});
  if (!item) return;
  const typeName = isList ? (kind === 'faq' ? '常见问题' : '系统公告') : pageNames[kind];
  dialog({
    title: (isList && !id ? '新增' : '编辑') + typeName,
    body:field(kind === 'faq' ? '问题' : '标题','title',item.title || pageNames[kind] || '',{max:200}) +
      field(kind === 'faq' ? '解答' : '正文','body',item.body || '',{multiline:true}) +
      (isList ? '<label class="check"><input name="published" value="yes" type="checkbox"' +
        (item.published ? ' checked' : '') + '>在用户服务中心发布</label>' : ''),
    onSubmit:(v) => {
      const payload = {kind,title:plain(v.title,'标题'),body:plain(v.body,'正文'),published:!isList || v.published === 'yes'};
      if (isList && id) payload.id = item.id;
      return api('/api/admin/content',payload);
    }
  });
}
function editSettings() {
  dialog({
    title:'编辑客服信息',
    body:field('客服电话','phone',state.settings.service_phone,{type:'tel',max:40,required:false}) +
      field('服务时间','hours',state.settings.service_hours,{max:80,required:false,placeholder:'例如 每日 09:00–18:00'}),
    onSubmit:(v) => api('/api/admin/settings', {service_phone:v.phone.trim(),service_hours:v.hours.trim()})
  });
}
$('#screen').addEventListener('click', (event) => {
  const button = event.target.closest('[data-action]');
  if (!button || !state) return;
  const id = button.dataset.id;
  switch (button.dataset.action) {
    case 'navigate': go(id); break;
    case 'credit': credit(id); break;
    case 'order-new': newOrder(); break;
    case 'order-detail': showOrder(id); break;
    case 'order-complete': showOrder(id,'completed'); break;
    case 'order-cancel': showOrder(id,'cancelled'); break;
    case 'refund': reviewRefund(id); break;
    case 'payment-profile': setPaymentProfile(id); break;
    case 'payment-new': editPaymentConfig(id); break;
    case 'payment-edit': editPaymentConfig(null,id); break;
    case 'payment-receipt': verifyReceipt(); break;
    case 'payment-sync': syncRefund(id); break;
    case 'complaint': reviewComplaint(id); break;
    case 'content-tab': contentTab = id; render(); break;
    case 'new-content': editContent(contentTab); break;
    case 'edit-content': editContent(contentTab,id); break;
    case 'edit-page': editContent(id); break;
    case 'settings': editSettings(); break;
  }
});

api('/api/me').then(enter).catch((error) => showLogin(error.status === 401 ? '' : error.message));
