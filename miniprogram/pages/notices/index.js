const api = require('../../utils/api')
const ui = require('../../utils/ui')
Page({
  data: { list: [], error: '', loading: true },
  async onShow() {
    this.setData({ loading: true, error: '' })
    try {
      const c = await api.request('/content')
      this.setData({ list: c.notices.map(x => Object.assign({}, x, { date: ui.date(x.updated_at) })) })
    } catch (e) { this.setData({ error: e.message }) }
    finally { this.setData({ loading: false }) }
  },
  open(e) { wx.navigateTo({ url: '/pages/detail/index?type=notice&id=' + encodeURIComponent(e.currentTarget.dataset.id) }) }
})
