const api = require('../../utils/api')
const ui = require('../../utils/ui')
const maxImages = 3
Page({
  data: { tab: 'form', ready: false, archived: true, phone: '', body: '', length: 0, choices: [], index: 0, photos: [],
    maxImages, list: [], busy: false, loading: false, error: '', listError: '' },
  async onLoad(o) {
    if (!ui.requireSession()) return
    this.preselected = o.order || ''
    await this.initialize()
  },
  async initialize() {
    try {
      const member = await api.request('/me')
      const archived = Boolean(member.demo)
      this.setData({ archived, ready: true, tab: archived ? 'list' : 'form', error: '' })
      if (archived) await this.history()
      else await this.orders()
    } catch(e) { this.setData({ ready: false, error: e.message }) }
  },
  async orders() {
    try {
      const records = (await api.request('/orders')).map(ui.orderView)
      const choices = [{ id: null, label: '不关联订单' }].concat(records)
      const index = Math.max(0, choices.findIndex(x => x.id && String(x.id) === this.preselected))
      this.setData({ choices, index, error: '' })
    } catch (e) { this.setData({ error: e.message }) }
  },
  async history() {
    this.setData({ loading: true, listError: '' })
    try {
      const records = await api.request('/complaints')
      const list = records.map(x => Object.assign({}, x, { at: ui.time(x.created_at),
        state: x.status === 'resolved' ? '已处理' : '待处理' }))
      this.setData({ list })
    } catch (e) { this.setData({ listError: e.message }) } finally { this.setData({ loading: false }) }
  },
  change(e) {
    if (this.data.busy || this.data.archived) return
    this.setData({ tab: e.currentTarget.dataset.tab })
    if (this.data.tab === 'list') this.history()
  },
  phone(e) { this.setData({ phone: e.detail.value }) },
  body(e) { this.setData({ body: e.detail.value, length: Array.from(e.detail.value).length }) },
  pick(e) { this.setData({ index: Number(e.detail.value) }) },
  choose() {
    const count = maxImages - this.data.photos.length
    if (!count || this.data.busy) return
    wx.chooseMedia({ count, mediaType: ['image'], sizeType: ['compressed'], sourceType: ['album','camera'],
      success: res => {
        const files = res.tempFiles
        if (files.some(f => f.size > 3 * 1024 * 1024)) { ui.toast('单张图片最多 3 MB'); return }
        this.setData({ photos: this.data.photos.concat(files.map(f => ({ path: f.tempFilePath, id: '' }))).slice(0, maxImages) })
      }, fail: e => { if (!/cancel/.test(e.errMsg)) ui.toast('无法选择图片，请检查相册权限') } })
  },
  remove(e) {
    if (this.data.busy) return
    this.setData({ photos: this.data.photos.filter((_, i) => i !== Number(e.currentTarget.dataset.i)) })
  },
  preview(e) { wx.previewImage({ current: e.currentTarget.dataset.path, urls: this.data.photos.map(x => x.path) }) },
  async evidence(e) {
    try {
      wx.showLoading({ title: '读取证据' })
      const path = await api.evidence(e.currentTarget.dataset.path)
      wx.hideLoading()
      wx.previewImage({ urls: [path] })
    } catch (err) { wx.hideLoading(); ui.showError(err) }
  },
  async submit() {
    if (this.data.busy || this.data.archived || !this.data.ready) return
    const phone = this.data.phone.trim(), body = this.data.body.trim()
    if (!/^1[3-9]\d{9}$/.test(phone)) { ui.toast('请输入有效的 11 位手机号码'); return }
    if (!body || Array.from(body).length > 140) { ui.toast('请填写 1 至 140 字的投诉描述'); return }
    this.setData({ busy: true, error: '' })
    try {
      const photoIds = []
      for (let i = 0; i < this.data.photos.length; i++) {
        const p = this.data.photos[i]
        const id = p.id || await api.upload(p.path)
        photoIds.push(id)
        if (!p.id) this.setData({ ['photos[' + i + '].id']: id })
      }
      const selected = this.data.choices[this.data.index]
      await api.request('/complaints', 'POST', { order_id: selected ? selected.id : null, phone, body, image_ids: photoIds })
      this.setData({ phone: '', body: '', length: 0, photos: [], index: 0, tab: 'list' })
      await this.history()
      ui.toast('反馈已提交')
    } catch (err) { this.setData({ error: err.message }) } finally { this.setData({ busy: false }) }
  }
})
