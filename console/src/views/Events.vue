<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">回调与事件</h1>
        <div class="page-desc">平台回调验签/幂等记录、业务事件出站队列与风险告警，排查「钱扣了但单没变」的第一现场。</div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="load()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新
        </button>
      </div>
    </div>

    <div class="card" style="overflow:hidden">
      <div class="card-head">
        <div class="pill-tabs">
          <button class="pill-tab" :class="{ active: tab === 'notifies' }" @click="tab = 'notifies'">平台回调 {{ data?.notifies?.length || 0 }}</button>
          <button class="pill-tab" :class="{ active: tab === 'outboxes' }" @click="tab = 'outboxes'">出站事件 {{ data?.outboxes?.length || 0 }}</button>
          <button class="pill-tab" :class="{ active: tab === 'alerts' }" @click="tab = 'alerts'">告警 {{ data?.alerts?.length || 0 }}</button>
        </div>
        <button class="btn btn-sm btn-ghost" @click="load()">刷新</button>
      </div>

      <!-- 回调 -->
      <div v-if="tab === 'notifies'" class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>接收时间</th>
              <th>渠道</th>
              <th>事件类型 / 事件 ID</th>
              <th>验签</th>
              <th>处理状态</th>
              <th>尝试</th>
              <th>备注</th>
              <th>报文</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !data"><td colspan="8"><div class="loading-line"><span class="spinner"></span>加载回调记录…</div></td></tr>
            <tr v-else-if="!data?.notifies?.length"><td colspan="8"><div class="empty-state"><div class="big">∅</div>暂无回调记录</div></td></tr>
            <tr v-for="n in data?.notifies || []" :key="n.dedupeKey">
              <td class="nowrap" style="font-size:12px">{{ fmtTime(n.receivedAt) }}</td>
              <td class="nowrap">{{ CHANNEL_LABEL[n.channel] || n.channel }}</td>
              <td>
                <div style="font-weight:550">{{ n.eventType || '—' }}</div>
                <div class="muted mono" style="font-size:11px">{{ n.eventId }}</div>
              </td>
              <td>
                <span class="badge" :class="isOk(n.verifyResult) ? 'badge-success' : 'badge-warn'">{{ n.verifyResult || '—' }}</span>
              </td>
              <td>
                <span class="badge" :class="processClass(n.processStatus)">{{ n.processStatus || '—' }}</span>
              </td>
              <td>{{ n.attempts }}</td>
              <td style="max-width:180px;font-size:12px">{{ n.note || '—' }}</td>
              <td style="min-width:200px">
                <details class="detail-code">
                  <summary>查看原始报文</summary>
                  <pre class="code-box" style="max-height:260px">{{ prettyJson(n.rawBody) }}</pre>
                  <pre v-if="n.headersJson" class="code-box" style="max-height:140px;margin-top:6px">{{ prettyJson(n.headersJson) }}</pre>
                </details>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 出站事件 -->
      <div v-else-if="tab === 'outboxes'" class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>发生时间</th>
              <th>事件类型</th>
              <th>渠道</th>
              <th>订单号</th>
              <th>退款单号</th>
              <th>序号</th>
              <th>投递状态</th>
              <th>尝试</th>
              <th>最近错误</th>
              <th>Payload</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !data"><td colspan="10"><div class="loading-line"><span class="spinner"></span>加载事件…</div></td></tr>
            <tr v-else-if="!data?.outboxes?.length"><td colspan="10"><div class="empty-state"><div class="big">∅</div>暂无出站事件</div></td></tr>
            <tr v-for="e in data?.outboxes || []" :key="e.eventId">
              <td class="nowrap" style="font-size:12px">{{ fmtTime(e.occurredAt) }}</td>
              <td>
                <div style="font-weight:550">{{ EVENT_TYPE_LABEL[e.eventType] || e.eventType }}</div>
                <div class="muted mono" style="font-size:11px">{{ e.eventId }}</div>
              </td>
              <td class="nowrap">{{ CHANNEL_LABEL[e.channel] || e.channel || '—' }}</td>
              <td class="mono" style="font-size:12px">
                <button v-if="e.outTradeNo" class="link-btn mono" @click="$router.push({ path: '/orders', query: { order: e.outTradeNo } })">{{ e.outTradeNo }}</button>
                <span v-else>—</span>
              </td>
              <td class="mono" style="font-size:12px">{{ e.outRefundNo || '—' }}</td>
              <td>#{{ e.sequence }}</td>
              <td>
                <span class="badge" :class="outboxClass(e.status)">{{ e.status || '—' }}</span>
                <div class="muted" style="font-size:11px">推送 {{ e.pushedAt ? fmtShortTime(e.pushedAt) : '—' }}</div>
              </td>
              <td>{{ e.attempts }}</td>
              <td style="max-width:180px;font-size:12px;color:var(--danger)">{{ e.lastError || '—' }}</td>
              <td style="min-width:180px">
                <details class="detail-code">
                  <summary>查看 payload</summary>
                  <pre class="code-box">{{ prettyJson(e.payload) }}</pre>
                </details>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 告警 -->
      <div v-else class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>时间</th>
              <th>级别</th>
              <th>告警类型</th>
              <th>关联订单 / 对象</th>
              <th>摘要</th>
              <th>详情</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !data"><td colspan="6"><div class="loading-line"><span class="spinner"></span>加载告警…</div></td></tr>
            <tr v-else-if="!data?.alerts?.length"><td colspan="6"><div class="empty-state"><div class="big">∅</div>暂无告警</div></td></tr>
            <tr v-for="a in data?.alerts || []" :key="a.alertId">
              <td class="nowrap" style="font-size:12px">{{ fmtTime(a.createdAt) }}</td>
              <td><span class="sev" :class="`sev-${a.severity}`">{{ a.severity }}</span></td>
              <td style="font-weight:550">{{ a.alertType }}</td>
              <td class="mono" style="font-size:12px">
                <button v-if="a.outTradeNo && !String(a.outTradeNo).startsWith('RECON-')" class="link-btn mono"
                        @click="$router.push({ path: '/orders', query: { order: a.outTradeNo } })">{{ a.outTradeNo }}</button>
                <span v-else>{{ a.outTradeNo || '—' }}</span>
              </td>
              <td style="max-width:300px">{{ a.summary }}</td>
              <td style="min-width:180px">
                <details v-if="a.detailJson" class="detail-code">
                  <summary>查看详情</summary>
                  <pre class="code-box">{{ prettyJson(a.detailJson) }}</pre>
                </details>
                <span v-else class="muted">—</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { api } from '../api'
import { CHANNEL_LABEL, EVENT_TYPE_LABEL, fmtShortTime, fmtTime, prettyJson } from '../utils'

const tab = ref('notifies')
const data = ref(null)
const loading = ref(false)
let timer = null

function isOk(v) {
  return ['PASS', 'OK', 'SUCCESS', 'VALID'].includes(String(v || '').toUpperCase())
}
function processClass(v) {
  const s = String(v || '').toUpperCase()
  if (['SUCCESS', 'DONE', 'PROCESSED', 'OK'].includes(s)) return 'badge-success'
  if (['DEAD', 'FAIL', 'FAILED'].includes(s)) return 'badge-danger'
  return 'badge-muted'
}
function outboxClass(v) {
  const s = String(v || '').toUpperCase()
  if (['PUSHED', 'DELIVERED', 'SUCCESS'].includes(s)) return 'badge-success'
  if (['FAILED', 'DEAD'].includes(s)) return 'badge-danger'
  return 'badge-warn'
}

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    data.value = await api('/events', { params: { limit: 150 } })
  } catch (e) {
    if (!silent) data.value = data.value || { notifies: [], outboxes: [], alerts: [] }
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  load()
  timer = setInterval(() => {
    if (document.visibilityState === 'visible') load(true)
  }, 15000)
})
onUnmounted(() => clearInterval(timer))
</script>
