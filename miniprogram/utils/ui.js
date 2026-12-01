function money(cents) { return (Number(cents || 0) / 100).toFixed(2) }
function cents(input) {
  const s = String(input).trim()
  if (!/^\d{1,8}(\.\d{1,2})?$/.test(s)) return 0
  const [units, fraction = ''] = s.split('.')
  return Number(units) * 100 + Number((fraction + '00').slice(0, 2))
}
function time(value) {
  if (!value) return ''
  const instant = Date.parse(value)
  if (!Number.isFinite(instant)) return String(value)
  // 柜点营业时间按北京时间展示，在不同设备时区保持一致。
  return new Date(instant + 8 * 3600000).toISOString().slice(0, 16).replace('T', ' ')
}
function date(value) { return time(value).slice(0, 10) }
function requestId() { return Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 12) }
function toast(message) { wx.showToast({ title: message, icon: 'none', duration: 2500 }) }
function confirm(title, content, confirmText = '确定') {
  return new Promise(resolve => wx.showModal({ title, content, confirmText, confirmColor: '#147451',
    success: res => resolve(res.confirm), fail: () => resolve(false) }))
}
function requireSession() {
  if (require('./api').token()) return true
  wx.reLaunch({ url: '/pages/home/index' })
  return false
}
function showError(error) { toast(error.message || '操作失败，请重试') }
function orderView(item) {
  const number = item.out_order_no || item.id
  const location = [item.cabinet, item.slot].filter(Boolean).join(' · ')
  const state = { active: '进行中', completed: '已完成', cancelled: '已取消' }[item.status] || item.status
  return Object.assign({}, item, { fee: money(item.amount_cents), number, location, state,
    started: time(item.started_at), ended: time(item.ended_at),
    label: [number, location].filter(Boolean).join(' · ') })
}
module.exports = { money, cents, time, date, requestId, toast, confirm, requireSession, showError, orderView }
