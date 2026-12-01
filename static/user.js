"use strict";
const app = document.querySelector("#app");
const modal = document.querySelector("#modal");
const toast = document.querySelector("#toast");
const paths = {
  orders: '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 8h6M9 12h6M9 16h4"/>',
  wallet:
    '<path d="M20 8V5a1 1 0 0 0-1-1L5 6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h15V8H5"/><path d="M20 12h-5v4h5"/>',
  bell: '<path d="M18 9a6 6 0 0 0-12 0c0 4-2 6-3 8h18c-1-2-3-4-3-8ZM10 21h4"/>',
  file: '<path d="M5 3h9l5 5v13H5zM14 3v6h5M8 13h8M8 16h6"/>',
  shield: '<path d="m12 2 8 3v6c0 5-4 9-8 11-4-2-8-6-8-11V5z"/><path d="m8 11 3 3 5-6"/>',
  chat: '<path d="M4 4h16v13H9l-5 4z"/><path d="M8 9h8M8 12h5"/>',
  headset:
    '<path d="M4 14v-3a8 8 0 0 1 16 0v5c0 3-2 5-5 5"/><rect x="3" y="11" width="4" height="7" rx="2"/><rect x="17" y="11" width="4" height="7" rx="2"/>',
  arrow: '<path d="M4 12h15m-6-6 6 6-6 6"/>',
  forward: '<path d="m9 5 7 7-7 7"/>',
  back: '<path d="m15 5-7 7 7 7"/>',
  user: '<circle cx="12" cy="8" r="4"/><path d="M4 21a8 8 0 0 1 16 0"/>',
  phone: '<path d="m6 3 4 4-2 3c1.5 3 3 4.5 6 6l3-2 4 4-2 3C10 21 3 14 3 5z"/>',
  copy: '<rect x="7" y="7" width="13" height="14" rx="2"/><path d="M4 16H3V3h12v1"/>',
};
const icon = (name) => '<svg class="ico" viewBox="0 0 24 24" aria-hidden="true">' + paths[name] + "</svg>";
function esc(value) {
  return String(value ?? "").replace(
    /[&<>"']/g,
    (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c],
  );
}
const money = (cents) => (Number(cents) / 100).toFixed(2);
const date = (value, short = false) =>
  value
    ? new Date(value).toLocaleString(
        "zh-CN",
        short
          ? { month: "2-digit", day: "2-digit" }
          : {
              year: "numeric",
              month: "2-digit",
              day: "2-digit",
              hour: "2-digit",
              minute: "2-digit",
              hour12: false,
            },
      )
    : "—";
const link = (route, label, style = "button") =>
  '<a class="' + style + '" href="#' + esc(route) + '">' + label + "</a>";
const empty = (label) => '<div class="empty">' + esc(label) + "</div>";
const list = (items) => '<div class="list">' + items.join("") + "</div>";
const rowlink = (route, symbol, label) =>
  link(route, icon(symbol) + '<strong class="grow">' + esc(label) + "</strong>" + icon("forward"), "rowlink");
const modeStatus = {
  active: "进行中",
  cancelled: "已取消",
  completed: "已完成",
  pending: "待审核",
  approved: "待线下打款",
  offline_paid: "已登记线下付款",
  legacy_approved: "历史审核记录",
  rejected: "已驳回",
  processing: "微信处理中",
  success: "微信退款成功",
  partial: "部分已退，余款已退回余额",
  closed: "退款已关闭",
  abnormal: "退款异常",
  open: "待处理",
  resolved: "已回复",
};
const chip = (s) =>
  '<span class="chip ' +
  (["pending", "open", "processing", "abnormal", "partial"].includes(s)
    ? "warm"
    : ["completed", "cancelled", "rejected", "closed"].includes(s)
      ? "gray"
      : "") +
  '">' +
  esc(modeStatus[s] || s) +
  "</span>";
const kv = (pairs) =>
  '<dl class="kv">' +
  pairs.map(([k, v]) => "<div><dt>" + esc(k) + "</dt><dd>" + esc(v) + "</dd></div>").join("") +
  "</dl>";
const articleBody = (body) => '<div class="bodytext">' + esc(body) + "</div>";
const page = (title, body, back = "home", action = "") =>
  '<section class="pagewrap">' +
  link(back, icon("back") + "返回", "back") +
  '<div class="head-row"><h1>' +
  esc(title) +
  "</h1>" +
  action +
  '</div><div class="stack">' +
  body +
  "</div></section>";
const tabs = (options, current) =>
  '<nav class="tabs">' +
  options
    .map(
      ([k, label]) =>
        '<a href="#' + k + '" ' + (current === k ? 'aria-current="page"' : "") + ">" + label + "</a>",
    )
    .join("") +
  "</nav>";
let me = null,
  content = null,
  desired = "",
  sequence = 0,
  noticeTimer,
  serviceOrder = "",
  pendingKey = null;
let returnToComplaint = "home";
async function api(path, method = "GET", body) {
  const opt = {
    method,
    headers: { Accept: "application/json" },
    credentials: "same-origin",
    cache: "no-store",
  };
  if (body instanceof FormData) opt.body = body;
  else if (body !== undefined) {
    opt.headers["Content-Type"] = "application/json";
    opt.body = JSON.stringify(body);
  }
  const response = await fetch("/api/" + path, opt);
  const json = await response.json().catch(() => ({}));
  if (!response.ok) {
    const err = new Error(json.error || "服务暂时无法连接，请重试");
    err.status = response.status;
    throw err;
  }
  return json;
}
function route() {
  let hash = location.hash.slice(1);
  return hash || "home";
}
function go(where) {
  if (route() === where) render();
  else location.hash = where;
}
function tell(text) {
  toast.textContent = text;
  clearTimeout(noticeTimer);
  noticeTimer = setTimeout(() => (toast.textContent = ""), 3500);
}
function dialog(title, body, buttons) {
  document.querySelector("#modal-content").innerHTML =
    "<h2>" + esc(title) + "</h2><p>" + body + '</p><div class="actions">' + buttons + "</div>";
  if (!modal.open) modal.showModal();
}
function idKey(kind, value) {
  const scope = [me.id, kind, value].join("/");
  if (!pendingKey || pendingKey.scope !== scope) {
    const bytes = crypto.getRandomValues(new Uint32Array(4));
    pendingKey = { scope, id: Array.from(bytes, (n) => n.toString(16).padStart(8, "0")).join("") };
  }
  return pendingKey.id;
}
const button = (label, action, cls = "button") =>
  '<button type="button" class="' + cls + '" data-action="' + action + '">' + label + "</button>";
const cancel = () => button("取消", "close", "button alt");
function orderOptions(orders, selected) {
  return (
    '<option value="">不关联订单</option>' +
    orders
      .map(
        (o) =>
          '<option value="' +
          esc(o.id) +
          '" ' +
          (String(o.id) === String(selected) ? "selected" : "") +
          ">" +
          esc([o.cabinet, o.slot, o.out_order_no || o.id].filter(Boolean).join(" · ")) +
          "</option>",
      )
      .join("")
  );
}
function quick(route, symbol, label, desc) {
  return link(
    route,
    '<span class="symbol">' +
      icon(symbol) +
      "</span><span><b>" +
      label +
      "</b><small>" +
      desc +
      "</small></span>",
    "quick",
  );
}
function historyNotice() {
  return (
    '<section class="card stack"><h2>历史账户</h2><p>可以查看原有订单和记录。办理新业务请登录或注册正式账号。</p><div class="actions">' +
    link("login", "账号登录") +
    link("register", "注册账号", "button alt") +
    "</div></section>"
  );
}
function home() {
  const notices = content.notices;
  const profile = me
    ? '<span class="avatar">' +
      esc(Array.from(me.name)[0]) +
      '</span><div class="profile-main"><h2>' +
      esc(me.name) +
      '</h2><div class="meta">用户 ID ' +
      esc(me.id) +
      " " +
      button("复制", "copy", "textbtn") +
      "</div></div>"
    : '<span class="avatar">' +
      icon("user") +
      '</span><div><h1>个人中心</h1><div class="fine">登录后查看订单和钱包</div></div>';
  const accountAction = me
    ? button("退出", "logout-confirm", "textbtn")
    : link("login", "登录 / 注册", "textbtn");
  const account =
    '<section class="card profile-card"><div class="section-head"><div class="profile">' +
    profile +
    "</div>" +
    accountAction +
    '</div><div class="quick-grid">' +
    quick("orders", "orders", "我的订单", "查看订单记录") +
    quick("wallet", "wallet", "我的钱包", me ? "余额 ¥" + money(me.balance_cents) : "余额与退款") +
    "</div></section>";
  const tools =
    '<section class="card"><h2>常用工具</h2>' +
    rowlink("notices", "bell", "系统公告") +
    rowlink("privacy", "shield", "隐私政策") +
    rowlink("terms", "file", "服务协议") +
    rowlink(me?.demo ? "complaints" : "complaint", "chat", "投诉反馈") +
    rowlink("service", "headset", "联系客服") +
    "</section>";
  const news =
    '<section class="card"><div class="section-head"><h2>最新公告</h2>' +
    link("notices", "查看全部", "textbtn") +
    "</div>" +
    (notices.length
      ? notices
          .slice(0, 2)
          .map((n) =>
            link(
              "notice/" + encodeURIComponent(n.id),
              '<span class="symbol news-head">' +
                icon("bell") +
                '</span><span class="grow"><strong>' +
                esc(n.title) +
                "</strong><br><time>" +
                date(n.updated_at) +
                "</time></span>" +
                icon("forward"),
              "entry",
            ),
          )
          .join("")
      : empty("暂无公告")) +
    "</section>";
  return (
    account +
    (me?.demo ? historyNotice() : "") +
    '<div class="home-grid"><div class="stack">' +
    tools +
    '</div><div class="stack">' +
    news +
    "</div></div>"
  );
}
function auth(isRegister) {
  return (
    '<section class="auth-wrap">' +
    link("home", icon("back") + "个人中心", "back") +
    '<div class="card"><h1>' +
    (isRegister ? "注册账号" : "账号登录") +
    "</h1>" +
    tabs(
      [
        ["login", "登录"],
        ["register", "注册"],
      ],
      isRegister ? "register" : "login",
    ) +
    '<form class="form" data-form="' +
    (isRegister ? "register" : "login") +
    '"><label class="field">账号<input name="name" autocomplete="username" required maxlength="40" ' +
    (isRegister ? 'minlength="2" placeholder="2 到 40 个字符"' : 'placeholder="请输入账号"') +
    ' ></label><label class="field">密码<input name="password" type="password" autocomplete="' +
    (isRegister ? "new-password" : "current-password") +
    '" required ' +
    (isRegister ? 'minlength="8" placeholder="至少 8 个字符"' : 'placeholder="请输入密码"') +
    ' ></label><button class="button">' +
    (isRegister ? "注册并登录" : "登录") +
    "</button></form></div></section>"
  );
}
const isClosed = (order) => ["completed", "cancelled"].includes(order.status);
function orderPage(orders, completed) {
  const subset = orders.filter((o) => isClosed(o) === completed);
  const rows = subset.map((o) =>
    link(
      "order/" + encodeURIComponent(o.id),
      '<div class="line"><h3>' +
        esc(o.cabinet || "服务订单") +
        "</h3>" +
        chip(o.status) +
        '</div><div class="line"><small>' +
        date(o.started_at) +
        "</small><strong>¥" +
        money(o.amount_cents) +
        '</strong></div><span class="meta">订单号 ' +
        esc(o.out_order_no || o.id) +
        "</span>",
      "card order-card",
    ),
  );
  const tabbar = tabs(
    [
      ["orders", "进行中"],
      ["completed", "已结束"],
    ],
    completed ? "completed" : "orders",
  );
  return page(
    "我的订单",
    tabbar +
      (rows.length
        ? list(rows)
        : '<div class="card">' + empty(completed ? "暂无已结束订单" : "暂无进行中的订单") + "</div>"),
    "home",
  );
}
function orderDetail(o) {
  if (!o) return page("订单详情", empty("未找到此订单"), "orders");
  const detail =
    '<div class="card stack"><div class="line"><h2>' +
    esc(o.cabinet || "服务订单") +
    "</h2>" +
    chip(o.status) +
    "</div>" +
    kv([
      ["商户订单号", o.out_order_no || o.id],
      ...(o.out_order_no && o.out_order_no !== o.id ? [["记录编号", o.id]] : []),
      ...(o.cabinet ? [["服务地点", o.cabinet]] : []),
      ...(o.slot ? [["柜号", o.slot]] : []),
      ["下单时间", date(o.started_at)],
      ["订单金额", "¥" + money(o.amount_cents)],
      ...(o.ended_at ? [["结束时间", date(o.ended_at)]] : []),
      ...(o.note ? [["订单备注", o.note]] : []),
    ]) +
    "</div>";
  return page(
    "订单详情",
    detail + link("service/" + encodeURIComponent(o.id), "咨询此订单", "button alt"),
    isClosed(o) ? "completed" : "orders",
  );
}
function wallet(w, refunds) {
  const hero =
    '<section class="card wallet-hero"><div class="fine">可用余额</div><div class="bigmoney">¥' +
    money(w.balance_cents) +
    '</div><div class="actions">' +
    (me?.demo ? "" : link("refund", "申请退款", "button alt small")) +
    link("rules", "退款规则", "button flat small") +
    "</div></section>";
  const rows = refunds
    ? w.refunds.map(
        (r) =>
          '<article class="card record"><div class="line"><strong>退款 ¥' +
          money(r.amount_cents) +
          "</strong>" +
          chip(me?.demo && r.status === "approved" ? "legacy_approved" : r.status) +
          '</div><div class="fine">' +
          date(r.created_at) +
          " · " +
          esc(r.id) +
          (r.channel === "wechat" ? " · 微信原路退款" : " · 线下结算") +
          "</div>" +
          (r.note ? '<p class="sub">' + esc(r.note) + "</p>" : "") +
          (r.settlement_reference
            ? '<p class="sub">付款凭据号 ' + esc(r.settlement_reference) + "</p>"
            : "") +
          "</article>",
      )
    : w.transactions.map(
        (t) =>
          '<article class="card record"><div class="line"><h3>' +
          esc(t.description) +
          "</h3><strong>" +
          (t.amount_cents >= 0 ? "+" : "−") +
          "¥" +
          money(Math.abs(t.amount_cents)) +
          '</strong></div><div class="fine">' +
          date(t.created_at) +
          "</div></article>",
      );
  return page(
    "我的钱包",
    hero +
      tabs(
        [
          ["wallet", "交易明细"],
          ["refunds", "退款记录"],
        ],
        refunds ? "refunds" : "wallet",
      ) +
      (rows.length ? list(rows) : '<div class="card">' + empty("暂无记录") + "</div>"),
  );
}
let refundWallet;
function refundable(wallet, receipt) {
  if (receipt) return Math.min(wallet.balance_cents, receipt.available_cents);
  const local = wallet.local_available_cents ?? wallet.balance_cents;
  const byReceipt = (wallet.receipts || []).reduce((sum, r) => sum + Number(r.available_cents), 0);
  return Math.min(wallet.balance_cents, Math.max(local, byReceipt));
}
function refund(w) {
  refundWallet = w;
  const rules = content.pages.refund;
  const receipts = (w.receipts || []).filter((r) => r.available_cents > 0);
  const original = receipts.length
    ? '<label class="field">微信原交易<select name="receipt_id"><option value="">按原充值单自动分配</option>' +
      receipts
        .map(
          (r) =>
            '<option value="' +
            esc(r.id) +
            '">' +
            esc(r.out_trade_no) +
            " · 可退 ¥" +
            money(Math.min(w.balance_cents, r.available_cents)) +
            "</option>",
        )
        .join("") +
      '</select></label><p class="help">审核通过后按原交易退回微信支付渠道，可在退款记录查看进度。</p>'
    : "";
  return page(
    "申请退款",
    '<form class="card form" data-form="refund">' +
      original +
      '<label class="field">退款金额（元）<input inputmode="decimal" name="amount" required placeholder="0.00" autocomplete="off"></label><span class="sub" id="available-refund">可退款余额 ¥' +
      money(refundable(w)) +
      '</span><button class="button" ' +
      (refundable(w) < 1 ? "disabled" : "") +
      ">提交退款申请</button></form>" +
      (rules
        ? '<article class="card stack"><h2>' +
          esc(rules.title) +
          "</h2>" +
          articleBody(rules.body) +
          "</article>"
        : ""),
    "wallet",
  );
}
function service(orders) {
  const current = orders.find((o) => String(o.id) === String(serviceOrder));
  const related =
    '<section class="card stack"><label class="field">关联订单<select id="svc-order">' +
    orderOptions(orders, serviceOrder) +
    "</select></label>" +
    (current
      ? kv([
          ["下单时间", date(current.started_at)],
          ["下单地点", [current.cabinet, current.slot].filter(Boolean).join(" · ") || "未登记"],
        ])
      : "") +
    "</section>";
  const faq =
    '<section class="card"><h2>常见问题</h2>' +
    (content.faqs.length
      ? content.faqs
          .map(
            (f) =>
              '<details class="faq"><summary>' +
              esc(f.title) +
              "</summary>" +
              articleBody(f.body) +
              "</details>",
          )
          .join("")
      : empty("暂无常见问题")) +
    "</section>";
  return page(
    "客服中心",
    related +
      faq +
      '<div class="card footer-actions">' +
      (content.settings.service_phone ? button(icon("phone") + " 联系客服", "call", "support-link") : "") +
      link(
        me?.demo ? "complaints" : "complaint/service",
        (me?.demo ? "历史反馈 " : "投诉反馈 ") + icon("forward"),
        "support-link",
      ) +
      "</div>",
  );
}
function complaint(orders) {
  return page(
    "投诉反馈",
    '<form class="card form" data-form="complaint"><label class="field">联系电话<input type="tel" inputmode="tel" name="phone" autocomplete="tel" maxlength="11" pattern="1[3-9][0-9]{9}" required placeholder="请输入 11 位手机号"></label><label class="field">扣费订单号<select name="order_id">' +
      orderOptions(orders, returnToComplaint === "service" ? serviceOrder : "") +
      '</select></label><label class="field">投诉描述<textarea name="body" maxlength="140" required placeholder="请描述您遇到的问题"></textarea><span id="count" class="help">0 / 140</span></label><label class="field">图片证据<input type="file" name="files" accept="image/jpeg,image/png,image/webp" multiple><span class="help">选填，最多 3 张，每张 3 MB 以内。图片可由管理员查看。</span></label><button class="button">提交反馈</button></form>',
    returnToComplaint,
    link("complaints", "我的反馈", "textbtn"),
  );
}
function complaintList(rows) {
  const articles = rows.map(
    (r) =>
      '<article class="card stack"><div class="line"><h3>反馈记录</h3>' +
      chip(r.status) +
      "</div>" +
      articleBody(r.body) +
      '<div class="meta">' +
      date(r.created_at) +
      " · " +
      esc(r.id) +
      "</div>" +
      (r.order_id ? '<div class="fine">关联订单 ' + esc(r.order_id) + "</div>" : "") +
      '<div class="pics">' +
      (r.images || [])
        .filter((src) => /^\/api\/images\/[A-Za-z0-9_-]+$/.test(src))
        .map(
          (src) =>
            '<a href="' +
            esc(src) +
            '" target="_blank" rel="noopener"><img alt="投诉图片" src="' +
            esc(src) +
            '"></a>',
        )
        .join("") +
      "</div>" +
      (r.reply ? '<div class="rule"><strong>客服回复</strong>' + articleBody(r.reply) + "</div>" : "") +
      "</article>",
  );
  return page(
    "我的反馈",
    articles.length ? list(articles) : '<div class="card">' + empty("暂无反馈记录") + "</div>",
    me?.demo ? "home" : "complaint",
  );
}
function notices() {
  return page(
    "系统公告",
    '<div class="card">' +
      (content.notices.length
        ? content.notices
            .map((n) =>
              link(
                "notice/" + encodeURIComponent(n.id),
                '<span class="grow"><h3>' +
                  esc(n.title) +
                  "</h3><time>" +
                  date(n.updated_at) +
                  "</time></span>" +
                  icon("forward"),
                "entry",
              ),
            )
            .join("")
        : empty("暂无系统公告")) +
      "</div>",
  );
}
function readArticle(a, back, title) {
  return page(
    title,
    a
      ? '<article class="card stack"><h2>' +
          esc(a.title) +
          "</h2>" +
          (a.updated_at ? "<time>" + date(a.updated_at) + "</time>" : "") +
          articleBody(a.body) +
          "</article>"
      : empty("暂无内容"),
    back,
  );
}
async function render() {
  const current = ++sequence;
  if (modal.open) modal.close();
  const at = route(),
    [name, param] = at.split("/");
  const open = ["home", "login", "register", "notice", "notices", "terms", "privacy", "rules", "service"];
  try {
    const user = await api("me").catch((err) => {
      if (err.status === 401) return null;
      throw err;
    });
    const info = await api("content");
    if (current !== sequence) return;
    me = user;
    content = info;
    if (!me && (!open.includes(name) || (name === "service" && param))) {
      desired = at;
      go("login");
      return;
    }
    let html;
    if (me?.demo && ["refund", "complaint"].includes(name)) {
      app.innerHTML = page(
        "办理新业务",
        historyNotice() + (name === "complaint" ? link("complaints", "查看历史反馈", "button alt") : ""),
      );
      document.title = "历史账户 · 储物柜服务";
      window.scrollTo(0, 0);
      return;
    }
    switch (name) {
      case "home":
        html = home();
        break;
      case "register":
      case "login":
        if (me && !me.demo) {
          go("home");
          return;
        }
        html = auth(name === "register");
        break;
      case "orders":
      case "completed":
        html = orderPage(await api("orders"), name === "completed");
        break;
      case "order":
        html = orderDetail((await api("orders")).find((o) => String(o.id) === param));
        break;
      case "wallet":
      case "refunds":
        html = wallet(await api("wallet"), name === "refunds");
        break;
      case "refund":
        html = refund(await api("wallet"));
        break;
      case "notices":
        html = notices();
        break;
      case "notice":
        html = readArticle(
          content.notices.find((n) => String(n.id) === param),
          "notices",
          "公告详情",
        );
        break;
      case "rules":
        html = readArticle(content.pages.refund, "wallet", "退款规则");
        break;
      case "terms":
      case "privacy":
        html = readArticle(content.pages[name], "home", name === "terms" ? "服务协议" : "隐私政策");
        break;
      case "service":
        if (param) serviceOrder = param;
        html = service(me ? await api("orders") : []);
        break;
      case "complaint":
        returnToComplaint = param === "service" ? "service" : "home";
        html = complaint(await api("orders"));
        break;
      case "complaints":
        html = complaintList(await api("complaints"));
        break;
      default:
        html = page("未找到页面", link("home", "返回个人中心"));
        break;
    }
    if (current !== sequence) return;
    app.innerHTML = html;
    document.title = (app.querySelector("h1")?.textContent || "个人中心") + " · 储物柜服务";
    window.scrollTo(0, 0);
  } catch (err) {
    if (current !== sequence) return;
    if (err.status === 401) {
      desired = at;
      go("login");
      return;
    }
    app.innerHTML = page(
      "暂时无法打开",
      '<div class="card stack"><p class="error" role="alert">' +
        esc(err.message) +
        "</p>" +
        button("重新加载", "reload") +
        "</div>",
    );
  }
}
function resumeLogin() {
  const next = desired || "home";
  desired = "";
  pendingKey = null;
  go(next);
}
function showError(host, msg) {
  const outlet = host.querySelector("[data-error]") || document.createElement("p");
  outlet.className = "error";
  outlet.dataset.error = "";
  outlet.setAttribute("role", "alert");
  outlet.textContent = msg;
  if (!outlet.parentNode) host.append(outlet);
  outlet.scrollIntoView({ block: "nearest" });
}
document.addEventListener("click", async (event) => {
  const btn = event.target.closest("[data-action]");
  if (!btn || btn.disabled) return;
  const action = btn.dataset.action;
  try {
    if (action === "close") {
      modal.close();
      return;
    }
    if (action === "reload") {
      await render();
      return;
    }
    if (action === "copy") {
      await navigator.clipboard.writeText(String(me.id));
      tell("已复制用户 ID");
      return;
    }
    if (action === "logout-confirm") {
      dialog(
        "退出登录",
        me.demo ? "当前账号仅可查阅历史记录，退出后需用正式账号登录。" : "确定退出当前账号？",
        cancel() + button("退出", "logout"),
      );
      return;
    }
    if (action === "logout") {
      btn.disabled = true;
      await api("logout", "POST", {});
      me = null;
      desired = "";
      serviceOrder = "";
      pendingKey = null;
      modal.close();
      go("home");
      return;
    }
    if (action === "call") {
      const s = content.settings,
        phone = (s.service_phone || "").replace(/[^\d+*#]/g, "");
      modal.classList.add("call-sheet");
      dialog(
        "联系客服",
        esc(s.service_phone || "") +
          (s.service_hours ? "<br><small>服务时间 " + esc(s.service_hours) + "</small>" : ""),
        button("关闭", "close", "button alt") +
          (phone ? '<a class="button" href="tel:' + esc(phone) + '">' + icon("phone") + " 拨打电话</a>" : ""),
      );
      return;
    }
  } catch (err) {
    if (action === "copy") {
      tell("请长按页面上的用户 ID 复制");
    } else if (modal.open) {
      showError(document.querySelector("#modal-content"), err.message);
    } else {
      tell(err.message);
    }
  } finally {
    btn.disabled = false;
  }
});
document.addEventListener("change", (event) => {
  if (event.target.name === "receipt_id" && refundWallet) {
    const selected = refundWallet.receipts.find((r) => String(r.id) === event.target.value);
    document.querySelector("#available-refund").textContent =
      "可退款余额 ¥" + money(refundable(refundWallet, selected));
  }
  if (event.target.id === "svc-order") {
    serviceOrder = event.target.value;
    go("service");
  }
});
document.addEventListener("input", (event) => {
  if (event.target.name === "body") {
    document.querySelector("#count").textContent = event.target.value.length + " / 140";
  }
});
document.addEventListener("submit", async (event) => {
  const form = event.target;
  if (!form.dataset.form) return;
  event.preventDefault();
  const btn = form.querySelector("button[type=submit],button:not([type])");
  if (btn.disabled) return;
  btn.disabled = true;
  const data = new FormData(form),
    kind = form.dataset.form;
  try {
    if (kind === "login" || kind === "register") {
      await api(kind, "POST", { name: data.get("name").trim(), password: data.get("password") });
      resumeLogin();
    } else if (kind === "refund") {
      const amount = data.get("amount").trim();
      if (!/^(?:0|[1-9]\d*)(?:\.\d{1,2})?$/.test(amount)) throw new Error("请输入最多两位小数的正金额");
      const [unit, fraction = ""] = amount.split(".");
      const cents = Number(unit) * 100 + Number(fraction.padEnd(2, "0"));
      const receipt = (refundWallet.receipts || []).find((r) => String(r.id) === data.get("receipt_id"));
      if (!Number.isSafeInteger(cents) || cents <= 0 || cents > refundable(refundWallet, receipt))
        throw new Error("申请金额应大于零且不超过可退余额");
      const payload = {
        amount_cents: cents,
        request_id: idKey("refund", cents + "/" + (receipt?.id || "auto")),
      };
      if (receipt) payload.receipt_id = receipt.id;
      await api("refunds", "POST", payload);
      pendingKey = null;
      tell("已提交退款申请");
      go("refunds");
    } else if (kind === "complaint") {
      if (!data.get("body").trim()) throw new Error("请填写投诉描述");
      const files = [...form.elements.files.files];
      if (
        files.length > 3 ||
        files.some(
          (f) => !["image/jpeg", "image/png", "image/webp"].includes(f.type) || f.size > 3 * 1024 * 1024,
        )
      )
        throw new Error("最多上传 3 张 JPEG、PNG 或 WebP 图片，每张不超过 3 MB");
      data.delete("files");
      files.forEach((f) => data.append("files", f));
      await api("complaints", "POST", data);
      tell("已提交反馈");
      go("complaints");
    }
  } catch (err) {
    showError(form, err.message);
  } finally {
    btn.disabled = false;
  }
});
modal.addEventListener("close", () => modal.classList.remove("call-sheet"));
modal.addEventListener("click", (event) => {
  if (event.target === modal) {
    const r = modal.getBoundingClientRect();
    if (
      event.clientX < r.left ||
      event.clientX > r.right ||
      event.clientY < r.top ||
      event.clientY > r.bottom
    )
      modal.close();
  }
});
window.addEventListener("hashchange", render);
render();
