const TOKEN_KEY = 'rilapay_console_token'

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setToken(token) {
  if (token) {
    localStorage.setItem(TOKEN_KEY, token)
  } else {
    localStorage.removeItem(TOKEN_KEY)
  }
}

function buildQuery(params) {
  if (!params) return ''
  const sp = new URLSearchParams()
  Object.entries(params).forEach(([k, v]) => {
    if (v === null || v === undefined || v === '') return
    sp.append(k, v)
  })
  const s = sp.toString()
  return s ? `?${s}` : ''
}

async function handleResponse(resp) {
  let json = null
  const text = await resp.text()
  try {
    json = text ? JSON.parse(text) : null
  } catch (e) {
    json = null
  }
  if (resp.status === 401 || resp.status === 503) {
    if (resp.status === 401) {
      setToken('')
      window.dispatchEvent(new Event('console:logout'))
    }
    const msg = (json && json.message) || `HTTP ${resp.status}`
    const err = new Error(msg)
    err.status = resp.status
    throw err
  }
  if (!resp.ok || (json && json.success === false)) {
    const msg = (json && json.message) || `请求失败（HTTP ${resp.status}）`
    const err = new Error(msg)
    err.code = json && json.code
    err.status = resp.status
    throw err
  }
  return json ? json.data : null
}

export async function api(path, opts = {}) {
  const { method = 'GET', body, params } = opts
  const headers = { 'X-Console-Token': getToken() }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const resp = await fetch(`/api/console${path}${buildQuery(params)}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined
  })
  return handleResponse(resp)
}

export async function apiBlob(path, opts = {}) {
  const { method = 'GET', params } = opts
  const resp = await fetch(`/api/console${path}${buildQuery(params)}`, {
    method,
    headers: { 'X-Console-Token': getToken() }
  })
  if (!resp.ok) {
    await handleResponse(resp)
    throw new Error('下载失败')
  }
  return resp.blob()
}

export function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}
