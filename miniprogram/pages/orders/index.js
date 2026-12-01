const api = require('../../utils/api')
const ui = require('../../utils/ui')
const tabs = [{ key: 'active', label: '进行中' }, { key: 'completed', label: '已完成' }, { key: 'cancelled', label: '已取消' }]
Page({
  data: { tabs, tab: 'active', all: [], items: [], expanded: '', error: '', loading: true },
  onShow() { if (ui.requireSession()) this.load() },
  async load() {
    this.setData({ loading: true, error: '' })
    try {
      this.setData({ all: (await api.request('/orders')).map(ui.orderView) })
      this.filter()
    } catch (e) { this.setData({ error: e.message }) }
    finally { this.setData({ loading: false }) }
  },
  filter() {
    this.setData({ items: this.data.all.filter(o => o.status === this.data.tab) })
  },
  change(e) { this.setData({ tab: e.currentTarget.dataset.tab, expanded: '' }); this.filter() },
  detail(e) {
    const id = e.currentTarget.dataset.id
    this.setData({ expanded: this.data.expanded === id ? '' : id })
  },
  support(e) { wx.navigateTo({ url: '/pages/support/index?id=' + encodeURIComponent(e.currentTarget.dataset.id || '') }) }
})
