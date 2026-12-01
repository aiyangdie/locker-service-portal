const api = require('../../utils/api')
const ui = require('../../utils/ui')
Page({
  data: { item: null, date: '', error: '' },
  onLoad(o) { this.optionsValue = o; this.load() },
  async load() {
    try {
      const { type, id } = this.optionsValue
      const c = await api.request('/content')
      const item = type === 'notice' ? c.notices.find(n => String(n.id) === id) : c.pages[type]
      if (!item || !item.title) throw new Error('该内容未发布或已下线')
      this.setData({ item, date: ui.date(item.updated_at), error: '' })
      wx.setNavigationBarTitle({ title: item.title })
    } catch (e) { this.setData({ error: e.message }) }
  }
})
