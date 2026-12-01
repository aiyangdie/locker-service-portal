const api = require('../../utils/api')
const ui = require('../../utils/ui')
const statuses = { pending: '待审核', approved: '待线下打款', offline_paid: '已线下结算', rejected: '已驳回', processing: '微信退款处理中',
  success: '微信退款成功', abnormal: '微信退款异常', closed: '微信退款已关闭', partial: '部分退款成功' }
Page({
  data: { tab: 'transactions', balance: '', channel: '', archived: true, transactions: [], refunds: [], receipts: [], loading: true, error: '' },
  onLoad(o) { if (o.tab === 'refunds') this.setData({ tab: 'refunds' }) },
  onShow() { if (ui.requireSession()) this.load() },
  async load() {
    this.setData({ loading: true, error: '' })
    try {
      const [w,member] = await Promise.all([api.request('/wallet'),api.request('/me')])
      const archived = Boolean(member.demo)
      const transactions = w.transactions.map(t => Object.assign({}, t, {
        change: (t.amount_cents > 0 ? '+' : '') + ui.money(t.amount_cents), at: ui.time(t.created_at)
      }))
      const refunds = w.refunds.map(r => Object.assign({}, r, {
        amount: ui.money(r.amount_cents), state: archived && r.status === 'approved' ? '历史审核通过' : (statuses[r.status] || r.status), at: ui.time(r.created_at)
      }))
      const receipts = (w.receipts || []).map(r => Object.assign({}, r, {
        total: ui.money(r.total_cents), available: ui.money(r.available_cents), at: ui.time(r.created_at)
      }))
      this.setData({ balance: ui.money(w.balance_cents), channel: w.channel || 'offline', archived, receipts, transactions, refunds })
    } catch (e) { this.setData({ error: e.message }) } finally { this.setData({ loading: false }) }
  },
  change(e) { this.setData({ tab: e.currentTarget.dataset.tab }) },
  rules() { wx.navigateTo({ url: '/pages/detail/index?type=refund' }) },
  refund() {
    if (this.data.archived) return
    wx.navigateTo({ url: '/pages/refund/index', events: { submitted: () => this.setData({ tab: 'refunds' }) } })
  }
})
