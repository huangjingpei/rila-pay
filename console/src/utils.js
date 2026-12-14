export const MODE_META = {
  REAL: { label: '真实', tone: 'danger', hint: '真实资金进入对公账户' },
  SANDBOX: { label: '沙箱', tone: 'info', hint: '接口与回调真实，资金虚拟、不进入对公账户' },
  MOCK: { label: '模拟', tone: 'purple', hint: '本地模拟渠道，不产生真实资金' },
  UNKNOWN: { label: '未知', tone: 'muted', hint: '' }
}

export const CHANNEL_LABEL = {
  ALIPAY: '支付宝',
  WECHAT: '微信支付'
}

export const SCENE_LABEL = {
  APP: 'APP 支付',
  H5: 'H5 支付',
  JSAPI: 'JSAPI',
  MINI_PROGRAM: '小程序',
  NATIVE: '扫码 / 当面付'
}

export const NEXT_ACTION_LABEL = {
  NONE: '无',
  SDK: 'SDK 拉起',
  QRCODE: '二维码',
  REDIRECT: '跳转链接',
  WAP_FORM: '表单提交'
}

export const STATUS_LABEL = {
  INIT: '待支付',
  PAYING: '支付中',
  PAID: '已支付',
  CLOSED: '已关闭',
  REFUNDING: '退款中',
  REFUNDED: '已全额退款',
  APPLIED: '已申请',
  PROCESSING: '处理中',
  SUCCESS: '成功',
  FAIL: '失败'
}

export const EVENT_TYPE_LABEL = {
  PAYMENT_SUCCEEDED: '支付成功',
  PAYMENT_CLOSED: '订单关闭',
  PAYMENT_ABNORMAL: '支付异常',
  REFUND_SUCCEEDED: '退款成功',
  REFUND_FAILED: '退款失败',
  RECON_COMPLETED: '对账完成'
}

export const DIFF_TYPE_LABEL = {
  LOCAL_ONLY: '本地有渠道无',
  CHANNEL_ONLY: '渠道有本地无',
  AMOUNT_MISMATCH: '金额不符',
  STATUS_MISMATCH: '状态不符',
  REFUND_MISMATCH: '退款不符'
}

export const TASK_STATUS_LABEL = {
  RUNNING: '执行中',
  SUCCESS: '成功',
  FAIL: '失败'
}

export function statusTone(status) {
  switch (status) {
    case 'PAID':
    case 'SUCCESS':
      return 'success'
    case 'PAYING':
    case 'INIT':
    case 'PROCESSING':
    case 'APPLIED':
    case 'RUNNING':
      return 'warn'
    case 'REFUNDING':
    case 'REFUNDED':
      return 'info'
    case 'CLOSED':
      return 'muted'
    case 'FAIL':
      return 'danger'
    default:
      return 'muted'
  }
}

export function yuan(cents) {
  const n = Number(cents || 0) / 100
  const sign = n < 0 ? '-' : ''
  return `${sign}¥${Math.abs(n).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}

export function yuanPlain(cents) {
  return (Number(cents || 0) / 100).toFixed(2)
}

export function toCents(yuanValue) {
  const n = Number(yuanValue)
  if (!Number.isFinite(n)) return NaN
  return Math.round(n * 100)
}

const timeFmt = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false
})

export function fmtTime(iso) {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const parts = timeFmt.formatToParts(d).reduce((acc, p) => {
    acc[p.type] = p.value
    return acc
  }, {})
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}:${parts.second}`
}

export function fmtShortTime(iso) {
  if (!iso) return '—'
  const s = fmtTime(iso)
  return s.length > 16 ? s.slice(5, 16) : s
}

export function prettyJson(value) {
  if (value === null || value === undefined || value === '') return ''
  if (typeof value === 'object') return JSON.stringify(value, null, 2)
  try {
    return JSON.stringify(JSON.parse(value), null, 2)
  } catch (e) {
    return String(value)
  }
}

export function todayStr(offsetDays = 0) {
  const d = new Date(Date.now() + offsetDays * 86400000)
  const parts = new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit'
  }).formatToParts(d).reduce((acc, p) => {
    acc[p.type] = p.value
    return acc
  }, {})
  return `${parts.year}-${parts.month}-${parts.day}`
}

export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch (e) {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    let ok = false
    try {
      ok = document.execCommand('copy')
    } catch (err) {
      ok = false
    }
    document.body.removeChild(ta)
    return ok
  }
}
