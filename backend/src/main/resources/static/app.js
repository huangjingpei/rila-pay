/* 公共前端工具：请求头、API 调用、轮询。全部为演示用途，生产前端应由服务端签名。 */
(function () {
  function uuid() {
    if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function (c) {
      var r = Math.random() * 16 | 0, v = c === 'x' ? r : (r & 0x3 | 0x8);
      return v.toString(16);
    });
  }

  function headers(extra) {
    var h = {
      'Content-Type': 'application/json; charset=utf-8',
      'X-Timestamp': String(Math.floor(Date.now() / 1000)),
      'X-Nonce': (uuid() + uuid()).replace(/-/g, '').slice(0, 24),
      'X-Request-Id': uuid()
    };
    if (extra) Object.keys(extra).forEach(function (k) { h[k] = extra[k]; });
    return h;
  }

  async function api(method, path, body, extraHeaders) {
    var options = { method: method, headers: headers(extraHeaders) };
    if (body !== undefined && body !== null) options.body = JSON.stringify(body);
    var resp = await fetch(path, options);
    var text = await resp.text();
    var data;
    try { data = text ? JSON.parse(text) : {}; } catch (e) { data = { code: 'PARSE_ERROR', message: text }; }
    if (!resp.ok && !data.code) {
      data = { success: false, code: 'HTTP_' + resp.status, message: text || ('HTTP ' + resp.status) };
    }
    data.httpStatus = resp.status;
    data.channelModeHeader = resp.headers.get('X-Channel-Mode');
    return data;
  }

  function yuan(cents) {
    if (cents === null || cents === undefined) return '-';
    return (Number(cents) / 100).toFixed(2);
  }

  function newTradeNo(prefix) {
    var d = new Date();
    var pad = function (n) { return String(n).padStart(2, '0'); };
    return (prefix || 'T') + String(d.getFullYear()).slice(2) + pad(d.getMonth() + 1) + pad(d.getDate())
      + pad(d.getHours()) + pad(d.getMinutes()) + pad(d.getSeconds()) + String(Math.floor(Math.random() * 90) + 10);
  }

  function show(el, html, kind) {
    el.className = (kind || 'okbox');
    el.innerHTML = html;
    el.style.display = 'block';
  }

  function hide(el) { el.style.display = 'none'; }

  function escapeHtml(text) {
    return String(text === null || text === undefined ? '' : text)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function poll(fn, intervalMs, shouldStop) {
    var timer = setInterval(async function () {
      try {
        var stop = await fn();
        if (stop) clearInterval(timer);
      } catch (e) { /* 轮询失败忽略，下次继续 */ }
    }, intervalMs);
    return function () { clearInterval(timer); };
  }

  window.Rila = { uuid: uuid, headers: headers, api: api, yuan: yuan, newTradeNo: newTradeNo, show: show, hide: hide, escapeHtml: escapeHtml, poll: poll };
})();
