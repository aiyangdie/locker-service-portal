// 填写对应环境在微信公众平台登记的 HTTPS 服务地址，路径应包括 /api。
const services = { devtools: 'http://127.0.0.1:8791/api', develop: '', trial: '', release: '' }

function environment() {
  const info = wx.getAccountInfoSync ? wx.getAccountInfoSync().miniProgram : {}
  const version = info.envVersion || 'release'
  const device = wx.getDeviceInfo ? wx.getDeviceInfo() : wx.getSystemInfoSync()
  const platform = String(device.platform || '').toLowerCase()
  const target = version === 'develop' && platform === 'devtools' ? 'devtools' : version
  const url = (services[target] || '').trim().replace(/\/+$/, '')
  const secure = /^https:\/\/[a-z0-9-]+(?:\.[a-z0-9-]+)+(?::\d+)?\/[^?#]*$/i.test(url) &&
    !/^https:\/\/(?:127\.|0\.0\.0\.0|localhost(?:[:/]|$))/i.test(url)
  const loopback = target === 'devtools' && /^http:\/\/(?:127\.0\.0\.1|localhost):\d+\/api$/.test(url)
  return {
    apiBase: secure || loopback ? url : '',
    passwordLogin: version === 'develop' || ['devtools', 'windows', 'mac'].includes(platform),
    error: secure || loopback ? '' : '当前版本尚未连接会员服务，请联系运营方配置 HTTPS 服务地址。'
  }
}
module.exports = { services, environment }
