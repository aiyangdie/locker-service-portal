const { environment } = require('../config')
function base() {
  const env = environment()
  if (!env.apiBase) throw new Error(env.error)
  return env.apiBase
}
function sessionKey() { return 'locker.session.' + environment().apiBase }

function token() { return wx.getStorageSync(sessionKey()) || '' }
function clear() { wx.removeStorageSync(sessionKey()) }
function headers(bearer) {
  return bearer ? { Authorization: 'Bearer ' + bearer } : {}
}
function check(status, data, bearer) {
  if (status >= 200 && status < 300) return data
  if (status === 401 && bearer && token() === bearer) {
    clear()
    const stack = getCurrentPages()
    if (stack.length && stack[stack.length - 1].route !== 'pages/home/index') {
      wx.reLaunch({ url: '/pages/home/index' })
    }
  }
  throw new Error((data && data.error) || '请求失败（' + status + '）')
}
async function request(path, method = 'GET', data) {
  const apiBase = base()
  const bearer = token()
  return new Promise((resolve, reject) => wx.request({
    url: apiBase + path, method, data, header: headers(bearer),
    success(res) {
      try { resolve(check(res.statusCode, res.data, bearer)) } catch (error) { reject(error) }
    },
    fail() { reject(new Error('连接失败，请检查网络与服务地址')) }
  }))
}
async function login(mode, name, password) {
  base()
  let result
  if (mode === 'wechat') {
    const code = await new Promise((resolve, reject) => wx.login({
      success: res => res.code ? resolve(res.code) : reject(new Error('未取得微信登录凭证')),
      fail: () => reject(new Error('微信登录未完成'))
    }))
    result = await request('/auth/wechat', 'POST', { code })
  } else if (mode === 'login' || mode === 'register') {
    if (!environment().passwordLogin) throw new Error('请使用微信登录')
    result = await request('/' + mode, 'POST', { name, password })
  } else {
    throw new Error('请选择登录方式')
  }
  if (!result.token) throw new Error('服务未返回登录凭证')
  if (result.role !== 'user') throw new Error('请使用会员账号，运营人员请前往管理后台')
  wx.setStorageSync(sessionKey(), result.token)
  return result
}
async function upload(filePath) {
  const apiBase = base()
  const bearer = token()
  return new Promise((resolve, reject) => wx.uploadFile({
    url: apiBase + '/uploads', name: 'file', filePath, header: headers(bearer),
    success(res) {
      try {
        const body = check(res.statusCode, JSON.parse(res.data), bearer)
        if (!body.id) throw new Error('图片上传未完成')
        resolve(body.id)
      } catch (error) { reject(error) }
    }, fail: () => reject(new Error('图片上传失败，请重试'))
  }))
}
async function evidence(path) {
  const apiBase = base()
  // 仅向当前后端的受保护图片路由发送会话凭证。
  const match = /^\/api\/images\/(\d+)$/.exec(path)
  if (!match) return Promise.reject(new Error('图片地址无效'))
  const url = apiBase + '/images/' + match[1]
  const bearer = token()
  return new Promise((resolve, reject) => wx.downloadFile({
    url, header: headers(bearer),
    success(res) {
      try {
        check(res.statusCode, null, bearer)
        resolve(res.tempFilePath)
      } catch (error) { reject(error) }
    }, fail: () => reject(new Error('图片加载失败'))
  }))
}
module.exports = { request, login, token, clear, upload, evidence, environment }
