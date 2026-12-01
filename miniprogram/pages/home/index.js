const api = require('../../utils/api')
const ui = require('../../utils/ui')
const tools = [
  { name: '系统公告', icon: 'notice', path: 'notices' }, { name: '隐私政策', icon: 'privacy', path: 'detail', query: '?type=privacy' },
  { name: '服务协议', icon: 'terms', path: 'detail', query: '?type=terms' }, { name: '投诉反馈', icon: 'complaint', path: 'complaint', auth: true },
  { name: '联系客服', icon: 'service', path: 'support' }
]
Page({
  data: { tools, user: null, passwordLogin: false, form: '', name: '', password: '', busy: false, error: '', balance: '' },
  onLoad() {
    const env = api.environment()
    this.setData({ passwordLogin: env.passwordLogin, error: env.error })
  },
  async onShow() {
    if (!api.token()) { this.setData({ user: null }); return }
    try {
      const user = await api.request('/me')
      this.setData({ user, balance: ui.money(user.balance_cents), error: '' })
    } catch (e) { this.setData({ error: e.message, user: api.token() ? this.data.user : null }) }
  },
  async signIn(e) {
    if (this.data.busy) return
    const mode = e.currentTarget.dataset.mode
    if (mode !== 'wechat' && (!this.data.name.trim() || !this.data.password)) {
      this.setData({ error: '请填写账号和密码' }); return
    }
    this.setData({ busy: true, error: '' })
    try {
      const user = await api.login(mode, this.data.name.trim(), this.data.password)
      this.setData({ user, balance: ui.money(user.balance_cents), form: '', name: '', password: '' })
    } catch (e) { this.setData({ error: e.message }) }
    finally { this.setData({ busy: false }) }
  },
  showForm(e) {
    const mode = e.currentTarget.dataset.mode
    this.setData({ form: this.data.form === mode ? '' : mode, password: '', error: api.environment().error })
  },
  inputName(e) { this.setData({ name: e.detail.value }) },
  inputPassword(e) { this.setData({ password: e.detail.value }) },
  async signOut() {
    if (!(await ui.confirm('退出当前账号', '确认退出当前登录？'))) return
    try { await api.request('/logout', 'POST', {}); api.clear(); this.setData({ user: null, error: '' }) }
    catch (e) { ui.showError(e) }
  },
  go(e) {
    const { path, query, auth } = e.currentTarget.dataset
    if (auth && !this.data.user) { ui.toast('请先登录'); return }
    wx.navigateTo({ url: '/pages/' + path + '/index' + (query || '') })
  },
  copy() {
    const u = this.data.user
    if (u) wx.setClipboardData({ data: String(u.openid || u.id) })
  }
})
