const api = require('../../utils/api')
const ui = require('../../utils/ui')
Page({
  data: { balance: '—', available: 0, walletLimit: 0, channel: '', receipts: [], chosen: 0,
    input: '', valid: false, busy: false, error: '' },
  async onShow() {
    if (!ui.requireSession()) return
    try {
      const [w,member] = await Promise.all([api.request('/wallet'),api.request('/me')])
      if (member.demo) {
        this.setData({ error: '此账号仅可查询历史退款记录', available: 0, valid: false })
        return
      }
      const receipts = (w.receipts || []).filter(r => r.available_cents > 0).map(r => Object.assign({}, r, {
        label: r.out_trade_no + ' · 可退 ¥' + ui.money(r.available_cents)
      }))
      const channel = w.channel || 'offline'
      const byReceipt = receipts.reduce((sum, r) => sum + Number(r.available_cents), 0)
      const limit = Math.min(w.balance_cents, channel === 'wechat' ? byReceipt : (w.local_available_cents ?? w.balance_cents))
      this.setData({ channel, walletLimit: limit, receipts: [{ id: null, label: '自动匹配原支付订单' }].concat(receipts),
        available: limit, balance: ui.money(limit), chosen: 0, error: '' })
      this.validate(this.data.input)
    } catch (e) { this.setData({ error: e.message, valid: false }) }
  },
  validate(value) {
    const amount = ui.cents(value)
    this.setData({ input: value, valid: amount > 0 && amount <= this.data.available })
  },
  input(e) { this.validate(e.detail.value) },
  receipt(e) {
    const chosen = Number(e.detail.value), item = this.data.receipts[chosen]
    const limit = chosen ? Math.min(this.data.walletLimit, Number(item.available_cents)) : this.data.walletLimit
    this.setData({ chosen, available: limit, balance: ui.money(limit) })
    this.validate(this.data.input)
  },
  all() { if (this.data.available > 0) this.validate(ui.money(this.data.available)) },
  rules() { wx.navigateTo({ url: '/pages/detail/index?type=refund' }) },
  async submit() {
    if (this.data.busy || !this.data.valid) return
    const amount = ui.cents(this.data.input)
    this.setData({ busy: true })
    try {
      if (!(await ui.confirm('申请退款', '申请退还 ¥' + ui.money(amount) + '，提交后可在退款记录查看进度。', '提交申请'))) return
      const receiptId = this.data.chosen ? this.data.receipts[this.data.chosen].id : null
      if (!this.pending || this.pending.amount !== amount || this.pending.receipt !== receiptId)
        this.pending = { amount, receipt: receiptId, key: ui.requestId() }
      await api.request('/refunds', 'POST', { amount_cents: amount, request_id: this.pending.key, receipt_id: receiptId })
      this.pending = null
      this.getOpenerEventChannel().emit('submitted')
      wx.navigateBack({ success: () => ui.toast('退款申请已提交') })
    } catch (e) { this.setData({ error: e.message }) } finally { this.setData({ busy: false }) }
  }
})
