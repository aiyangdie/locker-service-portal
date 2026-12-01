// Run with node tests/verify_miniprogram.cjs against the isolated 8792 test service.
// Native wx I/O is adapted to local HTTP; no WeChat login, phone call or payment is performed.
const path = require('node:path')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const { spawnSync } = require('node:child_process')
const workDir = path.resolve(__dirname, '../miniprogram')
const wechatTools =
  process.env.WECHAT_DEVTOOLS_HOME ||
  'C:/Program Files (x86)/Tencent/微信web开发者工具'
const executables = path.join(
  wechatTools,
  'resources/app.asar.unpacked/node_modules/wcc-exec',
)
const pages = require(path.join(workDir, 'app.json')).pages
const templateFiles = pages.map((page) => './' + page + '.wxml')
const styleFiles = [
  './app.wxss',
  ...pages
    .map((page) => './' + page + '.wxss')
    .filter((file) => fs.existsSync(path.join(workDir, file))),
]
function compile(name, inputs) {
  const exe = path.join(executables, name + '.exe')
  const res = spawnSync(exe, inputs, {
    cwd: workDir,
    encoding: 'utf8',
    windowsHide: true,
  })
  if (res.error) throw res.error
  if (res.status !== 0 || !res.stdout.length)
    throw Error(name + ' 编译失败 ' + res.stderr)
  return res.stdout
}
const compiledTemplates = compile('wcc', templateFiles)
compile('wcsc', styleFiles)
console.log(
  '官方编译器通过 WXML ' +
    templateFiles.length +
    '/' +
    templateFiles.length +
    '，WXSS ' +
    styleFiles.length +
    '/' +
    styleFiles.length,
)
const root = workDir
const profile = require(path.join(root, 'config'))
const apiOrigin = 'http://127.0.0.1:8792/api'
profile.services.devtools = apiOrigin
let environmentVersion = 'develop'
let platform = 'devtools'
let adminToken = ''
async function adminPost(route, payload, authenticated = true) {
  const headers = { 'Content-Type': 'application/json' }
  if (authenticated) headers.Authorization = 'Bearer ' + adminToken
  const res = await fetch(apiOrigin + route, {
    method: 'POST',
    headers,
    body: JSON.stringify(payload),
  })
  const result = await res.json()
  assert.ok(res.ok, route + ' ' + res.status + ' ' + (result.error || ''))
  return result
}
let dialed = '',
  screen = 'pages/home/index',
  nav = '',
  lastToast = '',
  paste = '',
  preview = '',
  calls = 0
const s = new Map()
const image = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/5WIAAAAASUVORK5CYII=',
  'base64',
)
global.getCurrentPages = () => [{ route: screen }]
global.wx = {
  getAccountInfoSync: () => ({
    miniProgram: { envVersion: environmentVersion },
  }),
  getDeviceInfo: () => ({ platform }),
  getStorageSync: (key) => s.get(key),
  setStorageSync: (key, value) => s.set(key, value),
  removeStorageSync: (key) => s.delete(key),
  async request(options) {
    calls++
    try {
      const r = await fetch(options.url, {
        method: options.method,
        headers: { ...options.header, 'Content-Type': 'application/json' },
        body:
          options.method === 'POST'
            ? JSON.stringify(options.data || {})
            : undefined,
      })
      options.success({ statusCode: r.status, data: await r.json() })
    } catch (e) {
      options.fail(e)
    }
  },
  async uploadFile(o) {
    const f = new FormData()
    f.set('file', new Blob([image], { type: 'image/png' }), 'evidence.png')
    try {
      const r = await fetch(o.url, {
        method: 'POST',
        headers: o.header,
        body: f,
      })
      o.success({ statusCode: r.status, data: await r.text() })
    } catch (e) {
      o.fail(e)
    }
  },
  async downloadFile(o) {
    try {
      const r = await fetch(o.url, { headers: o.header })
      assert.equal(r.headers.get('content-type'), 'image/jpeg')
      assert.equal(Buffer.from(await r.arrayBuffer()).readUInt16BE(0), 0xffd8)
      o.success({ statusCode: r.status, tempFilePath: 'local-evidence.png' })
    } catch (e) {
      o.fail(e)
    }
  },
  showModal: (o) => o.success({ confirm: true }),
  showToast: (o) => {
    lastToast = o.title
  },
  setClipboardData: (o) => {
    paste = o.data
  },
  setNavigationBarTitle() {},
  makePhoneCall: (o) => {
    dialed = o.phoneNumber
  },
  navigateTo: (o) => {
    nav = o.url
  },
  redirectTo: (o) => {
    nav = o.url
  },
  navigateBack: (o) => {
    nav = 'back'
    o.success?.()
  },
  reLaunch: (o) => {
    nav = o.url
  },
  showLoading() {},
  hideLoading() {},
  previewImage: (o) => {
    preview = o.urls[0]
  },
}
const compiler = { window: {}, console }
require('node:vm').runInNewContext(compiledTemplates, compiler)
function rendered(page, id, needle) {
  const tree = compiler.$gwx('./pages/' + id + '/index.wxml')(page.data, {}, {})
  assert.ok(
    JSON.stringify(tree).includes(String(needle)),
    id + ' missing rendered text ' + needle,
  )
}
let definition
global.Page = (o) => {
  definition = o
}
function page(id) {
  screen = 'pages/' + id + '/index'
  require(path.join(root, screen + '.js'))
  const page = {
    ...definition,
    data: structuredClone(definition.data),
    getOpenerEventChannel: () => ({ emit() {} }),
    setData(changes) {
      for (const [k, v] of Object.entries(changes)) {
        const p = k.match(/^photos\[(\d+)\]\.id$/)
        if (p) this.data.photos[Number(p[1])].id = v
        else this.data[k] = v
      }
    },
  }
  return page
}
function tap(dataset = {}) {
  return { currentTarget: { dataset } }
}
function check(name) {
  console.log('PASS ' + name)
}
;(async () => {
  const home = page('home')
  const memberName =
    'wxqa' +
    require('node:crypto').randomUUID().replaceAll('-', '').slice(0, 16)
  const memberPassword = require('node:crypto').randomBytes(16).toString('hex')
  const qaSecrets = JSON.parse(
    fs.readFileSync(path.resolve(workDir, '../.local/qa/secrets.json'), 'utf8'),
  )
  adminToken = (
    await adminPost(
      '/login',
      { name: 'admin', password: qaSecrets.admin },
      false,
    )
  ).token
  for (const version of ['trial', 'release']) {
    environmentVersion = version
    platform = 'ios'
    assert.equal(profile.environment().apiBase, '')
    assert.equal(profile.environment().passwordLogin, false)
    assert.ok(profile.environment().error.includes('HTTPS'))
  }
  environmentVersion = 'develop'
  platform = 'devtools'
  home.onLoad()
  assert.equal(home.data.passwordLogin, true)
  home.inputName({ detail: { value: memberName } })
  home.inputPassword({ detail: { value: memberPassword } })
  await home.signIn(tap({ mode: 'register' }))
  assert.ok(home.data.user, home.data.error)
  assert.equal(home.data.balance, '0.00')
  const userId = home.data.user.id
  await home.signOut()
  home.inputName({ detail: { value: memberName } })
  home.inputPassword({ detail: { value: memberPassword } })
  await home.signIn(tap({ mode: 'login' }))
  assert.equal(home.data.user.id, userId)
  await home.onShow()
  home.copy()
  assert.ok(paste.length)
  rendered(home, 'home', memberName)
  check('正式账号注册零余额、重新登录、个人中心与正式版本服务域名检查')
  const orders = page('orders')
  await orders.load()
  assert.equal(orders.data.all.length, 0)
  const external = memberName + '-O1',
    startedAt = new Date().toISOString()
  const merchantOrder = {
    user_id: userId,
    out_order_no: external,
    site_name: '验收服务点',
    box_label: 'A01',
    amount_cents: 265,
    status: 'active',
    started_at: startedAt,
    note: '验收备注',
  }
  await adminPost('/admin/orders', merchantOrder)
  await adminPost('/admin/orders', {
    ...merchantOrder,
    out_order_no: external + '-C',
    status: 'cancelled',
  })
  await orders.load()
  assert.equal(orders.data.items.length, 1)
  const order = orders.data.items[0]
  assert.equal(order.number, external)
  assert.equal(order.fee, '2.65')
  orders.detail(tap({ id: order.id }))
  rendered(orders, 'orders', order.note)
  await adminPost('/admin/orders/' + order.id + '/status', {
    status: 'completed',
  })
  await orders.load()
  orders.change(tap({ tab: 'completed' }))
  assert.equal(orders.data.items[0].id, order.id)
  orders.change(tap({ tab: 'cancelled' }))
  assert.equal(orders.data.items.length, 1)
  rendered(orders, 'orders', external + '-C')
  check('商户登记订单、详情和客服关联编号、完成与取消状态只读同步')
  const wallet = page('wallet')
  await wallet.load()
  assert.equal(wallet.data.balance, '0.00', wallet.data.error)
  await adminPost('/admin/credits', {
    user_id: userId,
    amount_cents: 2850,
    note: '线下退款验收入账',
    request_id: memberName + '-credit',
  })
  await wallet.load()
  assert.equal(wallet.data.balance, '28.50', wallet.data.error)
  const before = wallet.data.balance
  const refund = page('refund')
  await refund.onShow()
  refund.validate('99999')
  assert.equal(refund.data.valid, false)
  refund.validate('0.32')
  assert.equal(refund.data.valid, true)
  rendered(refund, 'refund', '0.32')
  await refund.submit()
  assert.equal(nav, 'back', refund.data.error)
  await wallet.load()
  assert.equal(wallet.data.refunds[0].amount, '0.32')
  assert.equal(wallet.data.refunds[0].state, '待审核')
  assert.equal(
    Math.round((Number(before) - Number(wallet.data.balance)) * 100),
    32,
  )
  wallet.change(tap({ tab: 'refunds' }))
  rendered(wallet, 'wallet', '待审核')
  check('钱包流水、退款校验与申请、待审核记录')
  await adminPost('/admin/refunds/' + wallet.data.refunds[0].id, {
    decision: 'approved',
    note: '隔离验收',
  })
  await wallet.load()
  assert.equal(wallet.data.refunds[0].state, '待线下打款')
  await adminPost('/admin/refunds/' + wallet.data.refunds[0].id + '/settle', {
    reference: 'QA-' + memberName,
  })
  await wallet.load()
  assert.equal(wallet.data.refunds[0].state, '已线下结算')
  rendered(wallet, 'wallet', '已线下结算')
  check('退款审核、线下凭证结算及余额流水')
  const content = await (await fetch(apiOrigin + '/content')).json()
  for (const kind of ['notice', 'faq', 'privacy', 'terms', 'refund']) {
    const existing =
      kind === 'notice'
        ? content.notices.length
        : kind === 'faq'
          ? content.faqs.length
          : content.pages[kind]
    if (!existing)
      await adminPost('/admin/content', {
        kind,
        title: '隔离验收 ' + kind,
        body: '独立测试库的内容发布验收。',
        published: true,
      })
  }
  const support = page('support')
  support.onLoad({ id: order.id })
  await support.onShow()
  assert.equal(support.data.selected.id, order.id)
  assert.ok(support.data.faqs.length)
  support.expand(tap({ id: support.data.faqs[0].id }))
  assert.equal(support.data.expanded, String(support.data.faqs[0].id))
  support.complaint()
  assert.equal(nav, '/pages/complaint/index?order=' + order.id)
  rendered(support, 'support', support.data.faqs[0].body)
  if (!support.data.phone) {
    support.call()
    assert.equal(support.data.phoneOpen, false)
    rendered(support, 'support', '在线反馈')
    // 验证有号码时的组件交互，不向外部线路拨号。
    support.setData({ phone: '000 000 0000', hours: '09:00–17:00' })
  }
  support.call()
  assert.equal(support.data.phoneOpen, true)
  rendered(support, 'support', '拨打电话')
  support.dial()
  assert.equal(dialed, support.data.phone.replace(/[\s-]/g, ''))
  support.closePhone()
  assert.equal(support.data.phoneOpen, false)
  check('客服关联订单、常见问题与投诉跳转')
  const complaint = page('complaint')
  await complaint.onLoad({ order: order.id })
  assert.equal(complaint.data.choices[complaint.data.index].id, order.id)
  complaint.phone({ detail: { value: '13800000000' } })
  complaint.body({
    detail: { value: '会员订单客服反馈与图片凭证回读验证。' },
  })
  complaint.setData({ photos: [{ path: 'test.png', id: '' }] })
  await complaint.submit()
  assert.equal(complaint.data.tab, 'list', complaint.data.error)
  const ticket = complaint.data.list[0]
  assert.equal(ticket.order_id, order.id)
  assert.ok(ticket.images[0])
  await complaint.evidence(tap({ path: ticket.images[0] }))
  assert.equal(preview, 'local-evidence.png', lastToast)
  rendered(complaint, 'complaint', ticket.body)
  check('投诉提交、上传、列表及鉴权图片回读')
  const notices = page('notices')
  await notices.onShow()
  assert.ok(notices.data.list.length, notices.data.error)
  rendered(notices, 'notices', notices.data.list[0].title)
  const detail = page('detail')
  for (const type of ['notice', 'privacy', 'terms', 'refund']) {
    detail.optionsValue = { type, id: String(notices.data.list[0].id) }
    await detail.load()
    assert.ok(detail.data.item.body, detail.data.error)
    rendered(detail, 'detail', detail.data.item.body)
  }
  check('公告列表、公告正文及三类规则')
  // 将本次新建的专属测试会员标记为旧账户，沿用它自己的已签发会话校验历史兼容。
  const markArchived = [
    'import argparse,json,pathlib,re,sys,local_run',
    'base=pathlib.Path(".local/qa")',
    'uid=int(sys.argv[1]); name=sys.argv[2]',
    'assert re.fullmatch(r"wxqa[0-9a-f]{16}",name)',
    'port=json.loads((base/"db.process.json").read_text())["port"]',
    'db=local_run.Runtime(argparse.Namespace(data_root=base,port=8792,db_port=port))',
    'db.secrets=json.loads((base/"secrets.json").read_text(encoding="utf8")); assert db.db_ready()',
    "sql=f\"UPDATE users SET demo=TRUE,name=CONCAT('体验用户',RIGHT(name,10)) WHERE id={uid} AND name='{name}' AND role='user'\"",
    'assert db.sql(sql).returncode==0',
  ].join('\n')
  const fixture = spawnSync(
    'python',
    ['-c', markArchived, String(userId), memberName],
    {
      cwd: path.resolve(workDir, '..'),
      encoding: 'utf8',
      windowsHide: true,
    },
  )
  assert.equal(fixture.status, 0, fixture.stderr)
  await home.onShow()
  assert.equal(home.data.user.name, '历史会员 ' + userId)
  await wallet.load()
  assert.equal(wallet.data.archived, true)
  assert.equal(wallet.data.refunds.length, 1)
  await complaint.initialize()
  assert.equal(complaint.data.archived, true)
  assert.equal(complaint.data.tab, 'list')
  assert.equal(complaint.data.list[0].id, ticket.id)
  await orders.load()
  assert.equal(orders.data.all.length, 2)
  await refund.onShow()
  assert.equal(refund.data.valid, false)
  assert.ok(refund.data.error.includes('历史'))
  rendered(complaint, 'complaint', '历史反馈')
  check('历史账户沿用本人会话仅查看订单、退款和反馈')
  await home.signOut()
  assert.equal(home.data.user, null)
  assert.equal(s.size, 0)
  check('退出登录及清除本地凭证')
  const liveReceipts = [
    { id: null, label: '自动匹配原支付订单' },
    {
      id: 11,
      label: '原单-A · 可退 ¥10.00',
      out_trade_no: '原单-A',
      available: '10.00',
    },
  ]
  wallet.setData({
    channel: 'wechat',
    tab: 'refunds',
    receipts: liveReceipts.slice(1),
    refunds: [{ id: 'R-test', amount: '2.00', state: '微信退款成功' }],
  })
  rendered(wallet, 'wallet', '微信退款成功')
  rendered(wallet, 'wallet', '原单-A')
  refund.setData({ channel: 'wechat', receipts: liveReceipts, chosen: 1 })
  rendered(refund, 'refund', '原单-A · 可退')
  check('独立页面数据验证微信原单与退款结果标签')
  console.log(
    'real_backend_json_requests=' +
      calls +
      ' evidence_uploads=1 evidence_downloads=1 routes=8/8',
  )
})().catch((e) => {
  console.error(e.stack)
  process.exitCode = 1
})
