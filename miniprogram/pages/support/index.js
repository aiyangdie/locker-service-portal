const api = require('../../utils/api')
const ui = require('../../utils/ui')
Page({
  data: { orders: [], selected: null, selectedIndex: 0, faqs: [], expanded: '', phone: '', hours: '', error: '', phoneOpen: false, archived: false },
  onLoad(o) { this.initialOrder = o.id || '' },
  async onShow() {
    try {
      const content = await api.request('/content')
      this.setData({ faqs: content.faqs, phone: content.settings.service_phone, hours: content.settings.service_hours, error: '' })
      const [rows, member] = api.token() ? await Promise.all([api.request('/orders'), api.request('/me')]) : [[], null]
      const orders = rows.map(ui.orderView)
      const id = this.data.selected ? this.data.selected.id : this.initialOrder
      const index = Math.max(0, orders.findIndex(x => String(x.id) === String(id)))
      this.setData({ orders, selectedIndex: index, selected: orders[index] || null, archived: Boolean(member && member.demo) })
    } catch (e) { this.setData({ error: e.message }) }
  },
  change(e) {
    const index = Number(e.detail.value)
    this.setData({ selectedIndex: index, selected: this.data.orders[index] })
  },
  expand(e) {
    const value = String(e.currentTarget.dataset.id)
    this.setData({ expanded: this.data.expanded === value ? '' : value })
  },
  complaint() {
    if (!api.token()) { ui.toast('请先到个人中心登录'); return }
    const q = this.data.selected ? '?order=' + encodeURIComponent(this.data.selected.id) : ''
    wx.navigateTo({ url: '/pages/complaint/index' + q })
  },
  call() {
    const phone = this.data.phone
    if (!phone) { ui.toast('暂未设置客服电话'); return }
    this.setData({ phoneOpen: true })
  },
  closePhone() { this.setData({ phoneOpen: false }) },
  keepOpen() {},
  dial() {
    if (!this.data.phoneOpen) return
    wx.makePhoneCall({ phoneNumber: String(this.data.phone).replace(/[\s-]/g, ''),
      fail: e => { if (!/cancel/.test(e.errMsg)) ui.toast('拨打失败，请检查设备拨号功能') } })
  }
})
