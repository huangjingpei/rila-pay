<template>
  <Drawer @close="$emit('close')">
    <template #header>
      <div class="flex gap-8 wrap">
        <div style="font-weight:700;font-size:16px">订单详情</div>
        <Badge v-if="order" kind="status" :value="order.status" />
        <Badge v-if="order" kind="mode" :value="order.channelMode || 'UNKNOWN'" />
        <Badge v-if="order" tone="muted">{{ CHANNEL_LABEL[order.channel] || order.channel }} · {{ SCENE_LABEL[order.scene] || order.scene }}</Badge>
      </div>
      <div v-if="order" class="mono muted" style="margin-top:6px;display:flex;align-items:center;gap:8px;flex-wrap:wrap">
        {{ order.outTradeNo }}
        <CopyBtn :text="order.outTradeNo" label="复制单号" />
      </div>
    </template>

    <div v-if="loading && !detail" class="loading-line"><span class="spinner"></span>加载订单详情…</div>
    <div v-else-if="error && !detail" class="notice notice-danger">{{ error }}</div>
    <template v-else-if="order">
      <div v-if="error" class="notice notice-danger" style="margin-bottom:14px">{{ error }}</div>

      <!-- 操作栏 -->
      <div class="flex gap-8 wrap" style="margin-bottom:18px">
        <button class="btn btn-primary btn-sm" :disabled="!!busy" @click="refreshQuery">
          <span v-if="busy === 'query'" class="spinner" style="width:12px;height:12px"></span>
          刷新查单
        </button>
        <button class="btn btn-sm" :disabled="!!busy" @click="syncOrder">
          <span v-if="busy === 'sync'" class="spinner" style="width:12px;height:12px"></span>
          强制同步
        </button>
        <button v-if="canClose" class="btn btn-danger btn-sm" :disabled="!!busy" @click="closeOrder">关闭订单</button>
        <button v-if="canRefund && !refundForm.show" class="btn btn-success btn-sm" @click="openRefundForm">发起退款</button>
        <span v-if="polling" class="muted" style="font-size:12px;display:inline-flex;align-items:center;gap:5px">
          <span class="spinner" style="width:11px;height:11px"></span>等待支付结果（自动刷新）
        </span>
        <span v-if="lastAction" class="muted" style="font-size:12px">{{ lastAction }}</span>
      </div>

      <!-- 金额条 -->
      <div class="drawer-section">
        <div class="stat-strip">
          <div class="strip-item"><div class="k">应付金额</div><div class="v">{{ yuan(order.amount) }}</div></div>
          <div class="strip-item"><div class="k">实收金额</div><div class="v" style="color:var(--success)">{{ yuan(order.paidAmount) }}</div></div>
          <div class="strip-item"><div class="k">已退金额</div><div class="v" style="color:var(--warn)">{{ yuan(order.refundedAmount) }}</div></div>
          <div class="strip-item"><div class="k">剩余可退</div><div class="v">{{ yuan(Math.max(0, order.paidAmount - order.refundedAmount)) }}</div></div>
        </div>
      </div>

      <!-- 支付参数 / 拉起方式 -->
      <div class="drawer-section">
        <div class="drawer-section-title">支付参数与拉起方式</div>

        <!-- 沙箱引导 -->
        <div v-if="isSandbox" class="notice notice-info" style="margin-bottom:12px">
          <div>
            <b>支付宝沙箱支付（资金虚拟，不进入对公账户）</b>
            <div style="margin-top:4px">
              <template v-if="order.scene === 'APP'">
                在已安装「支付宝客户端沙箱版」、并以<b>沙箱买家账号</b>登录的手机上，由 Rilapay Android App 使用下方
                <span class="code-inline">orderStr</span> 拉起收银台完成付款（正式版支付宝无法登录沙箱买家账号）。
              </template>
              <template v-else-if="order.scene === 'NATIVE'">
                使用手机上的沙箱版支付宝扫描下方二维码完成付款。
              </template>
              <template v-else-if="order.scene === 'H5'">
                点击「在新窗口打开支付表单」，使用沙箱买家账号在沙箱页面完成付款。
              </template>
              付款完成后本页会自动刷新状态，也可以点击「刷新查单」立即向沙箱网关查询。
            </div>
          </div>
        </div>

        <!-- MOCK 模拟收银台动作 -->
        <div v-if="isMock" class="notice notice-purple" style="margin-bottom:12px;display:block">
          <div><b>MOCK 模拟渠道（不产生真实资金）</b></div>
          <div style="margin-top:4px;margin-bottom:10px">
            下面每个动作都会由模拟平台按真实签名报文回调本系统，用于验证支付成功、重复回调幂等、掉单、关单后到账等链路。
          </div>
          <div class="flex gap-8 wrap">
            <button class="btn btn-success btn-sm" :disabled="!!busy || !canMockPay" @click="mockAction('PAY_SUCCESS')">模拟支付成功</button>
            <button class="btn btn-sm" :disabled="!!busy || !canMockPay" @click="mockAction('PAY_SUCCESS_NO_NOTIFY')">支付成功但不发回调</button>
            <button class="btn btn-sm" :disabled="!!busy || !canMockPay" @click="mockAction('PAY_SUCCESS_DUPLICATE')">连续投递 3 次回调</button>
            <button class="btn btn-sm" :disabled="!!busy" @click="mockAction('PAY_SUCCESS_AFTER_CLOSE')">关单后补发成功回调</button>
            <button class="btn btn-danger btn-sm" :disabled="!!busy || !canMockPay" @click="mockAction('PAY_FAIL')">用户放弃支付</button>
            <button class="btn btn-sm" :disabled="!!busy" @click="mockRefundFail">下一次退款模拟失败</button>
          </div>
          <div v-if="isMock && order.status !== 'PAYING' && order.status !== 'INIT'" class="muted" style="font-size:12px;margin-top:8px">
            当前订单状态为 {{ STATUS_LABEL[order.status] }}，模拟支付动作仅在待支付/支付中可用。
          </div>
        </div>

        <template v-if="hasParams">
          <!-- 二维码 -->
          <div v-if="qrValue" style="display:flex;gap:16px;align-items:flex-start;flex-wrap:wrap;margin-bottom:12px">
            <div class="qr-box">
              <img :src="qrUrl(qrValue)" alt="支付二维码" />
            </div>
            <div class="grow" style="min-width:220px">
              <div class="field-label">扫码 / 拉起地址</div>
              <div class="code-inline break-all" style="display:block;padding:8px 10px;margin:6px 0">{{ qrValue }}</div>
              <div class="flex gap-8 wrap">
                <CopyBtn :text="qrValue" label="复制地址" />
                <a v-if="/^https?:/i.test(qrValue)" class="btn btn-sm" :href="qrValue" target="_blank" rel="noopener">打开链接</a>
              </div>
            </div>
          </div>

          <!-- 跳转链接 -->
          <div v-if="redirectValue" style="margin-bottom:12px">
            <div class="field-label">支付跳转链接</div>
            <div class="code-inline break-all" style="display:block;padding:8px 10px;margin:6px 0">{{ redirectValue }}</div>
            <div class="flex gap-8 wrap">
              <CopyBtn :text="redirectValue" label="复制链接" />
              <a v-if="/^https?:/i.test(redirectValue)" class="btn btn-sm btn-primary" :href="redirectValue" target="_blank" rel="noopener">打开收银台</a>
            </div>
          </div>

          <!-- orderStr -->
          <div v-if="orderStr" style="margin-bottom:12px">
            <div class="flex gap-8" style="margin-bottom:6px;align-items:center">
              <span class="field-label">orderStr（客户端 SDK 拉起参数）</span>
              <CopyBtn :text="orderStr" label="复制 orderStr" />
            </div>
            <pre class="code-box">{{ orderStr }}</pre>
          </div>

          <!-- 支付宝 H5 表单 -->
          <div v-if="formHtml" style="margin-bottom:12px">
            <div class="flex gap-8" style="margin-bottom:6px;align-items:center">
              <span class="field-label">支付表单（自动提交到支付网关）</span>
              <button class="btn btn-sm btn-primary" @click="openFormHtml(formHtml)">在新窗口打开支付表单</button>
            </div>
            <details class="detail-code">
              <summary>查看表单 HTML</summary>
              <pre class="code-box">{{ formHtml }}</pre>
            </details>
          </div>

          <!-- 其余参数 -->
          <div v-if="otherParams.length" class="kv-grid" style="margin-bottom:10px;background:#f8fafc;border:1px solid var(--line-2);border-radius:10px;padding:12px 14px">
            <div v-for="[k, v] in otherParams" :key="k" class="kv-item" :class="{ wide: String(v).length > 48 }">
              <div class="k mono">{{ k }}</div>
              <div class="v mono break-all">{{ v }}</div>
            </div>
          </div>

          <details class="detail-code">
            <summary>查看完整 channelParams JSON</summary>
            <pre class="code-box">{{ prettyJson(order.channelParams) }}</pre>
          </details>
        </template>
        <div v-else class="empty-state" style="padding:18px;border:1px dashed var(--line);border-radius:10px">
          尚未生成支付参数（订单可能未完成预支付）
        </div>
      </div>

      <!-- 退款 -->
      <div class="drawer-section">
        <div class="drawer-section-title">
          退款记录
          <span class="count">共 {{ detail.refunds.length }} 笔</span>
          <button v-if="canRefund && !refundForm.show" class="btn btn-sm btn-success" style="margin-left:auto" @click="openRefundForm">发起退款</button>
        </div>

        <div v-if="refundForm.show" class="card card-pad" style="margin-bottom:12px;background:#fbfdfc">
          <div class="form-grid">
            <div class="field">
              <label>退款金额（元）</label>
              <input v-model="refundForm.amountYuan" class="input" type="number" min="0.01" step="0.01" placeholder="0.10" />
            </div>
            <div class="field">
              <label>退款原因</label>
              <input v-model.trim="refundForm.reason" class="input" maxlength="80" placeholder="控制台退款" />
            </div>
            <div class="span-2 flex gap-8 wrap">
              <button class="btn btn-sm" type="button" @click="refundForm.amountYuan = yuanPlain(remaining)">全额剩余（{{ yuan(remaining) }}）</button>
              <button class="btn btn-sm" type="button" @click="refundForm.amountYuan = yuanPlain(Math.floor(remaining / 2))" :disabled="remaining < 2">退一半（{{ yuan(Math.floor(remaining / 2)) }}）</button>
            </div>
          </div>
          <div v-if="refundForm.error" class="form-error" style="margin-top:10px">{{ refundForm.error }}</div>
          <div class="flex gap-8" style="margin-top:12px;justify-content:flex-end">
            <button class="btn btn-sm" :disabled="refundForm.submitting" @click="refundForm.show = false">取消</button>
            <button class="btn btn-primary btn-sm" :disabled="refundForm.submitting" @click="submitRefund">
              <span v-if="refundForm.submitting" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
              确认退款
            </button>
          </div>
          <div class="hint" style="margin-top:8px">
            沙箱/真实渠道会同步请求退款接口，结果以渠道返回与异步回调为准；部分退款后订单状态仍为「已支付」，累计退满后变为「已全额退款」。
          </div>
        </div>

        <div v-if="detail.refunds.length" class="card" style="overflow:hidden">
          <div class="table-wrap">
            <table class="table">
              <thead>
                <tr>
                  <th>退款单号</th>
                  <th>金额</th>
                  <th>状态</th>
                  <th>原因</th>
                  <th>渠道退款号</th>
                  <th>时间</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in detail.refunds" :key="r.outRefundNo">
                  <td class="mono nowrap">{{ r.outRefundNo }}</td>
                  <td class="amount">{{ yuan(r.refundAmount) }}</td>
                  <td>
                    <Badge kind="status" :value="r.status" />
                    <div v-if="r.failCode" class="muted" style="font-size:11px">失败码 {{ r.failCode }}</div>
                  </td>
                  <td>{{ r.reason || '—' }}</td>
                  <td class="mono" style="font-size:12px">{{ r.channelRefundNo || '—' }}</td>
                  <td class="nowrap" style="font-size:12px">{{ fmtTime(r.refundedAt || r.createdAt) }}</td>
                  <td class="nowrap">
                    <button class="btn btn-sm" :disabled="!!busy" @click="queryRefund(r.outRefundNo)">刷新</button>
                    <button v-if="r.status === 'FAIL' || r.status === 'APPLIED'" class="btn btn-sm" style="margin-left:4px" :disabled="!!busy" @click="retryRefund(r.outRefundNo)">重试</button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
        <div v-else class="empty-state" style="padding:16px;border:1px dashed var(--line);border-radius:10px">
          暂无退款记录
        </div>
      </div>

      <!-- 基础信息 -->
      <div class="drawer-section">
        <div class="drawer-section-title">基础信息</div>
        <div class="kv-grid">
          <div class="kv-item"><div class="k">商品标题</div><div class="v">{{ order.subject }}</div></div>
          <div class="kv-item"><div class="k">商品描述</div><div class="v">{{ order.description || '—' }}</div></div>
          <div class="kv-item"><div class="k">订单状态</div><div class="v">{{ STATUS_LABEL[order.status] || order.status }}（{{ order.status }}）</div></div>
          <div class="kv-item"><div class="k">渠道 / 场景</div><div class="v">{{ CHANNEL_LABEL[order.channel] || order.channel }} / {{ SCENE_LABEL[order.scene] || order.scene }}</div></div>
          <div class="kv-item"><div class="k">渠道模式</div><div class="v"><Badge kind="mode" :value="order.channelMode || 'UNKNOWN'" /></div></div>
          <div class="kv-item"><div class="k">NextAction</div><div class="v">{{ NEXT_ACTION_LABEL[order.nextAction] || order.nextAction }}</div></div>
          <div class="kv-item"><div class="k">创建时间</div><div class="v">{{ fmtTime(order.createdAt) }}</div></div>
          <div class="kv-item"><div class="k">过期时间</div><div class="v">{{ fmtTime(order.expireAt) }}</div></div>
          <div class="kv-item"><div class="k">支付时间</div><div class="v">{{ fmtTime(order.paidAt) }}</div></div>
          <div class="kv-item"><div class="k">关闭时间 / 原因</div><div class="v">{{ fmtTime(order.closedAt) }}<span v-if="order.closeReason"> · {{ order.closeReason }}</span></div></div>
          <div class="kv-item">
            <div class="k">渠道交易号</div>
            <div class="v mono">{{ order.channelTradeNo || '—' }}</div>
          </div>
          <div class="kv-item"><div class="k">AppId</div><div class="v mono">{{ order.appId || '—' }}</div></div>
          <div class="kv-item"><div class="k">客户端 IP</div><div class="v mono">{{ order.clientIp || '—' }}</div></div>
          <div class="kv-item"><div class="k">attach</div><div class="v mono">{{ order.attach || '—' }}</div></div>
          <div class="kv-item wide" v-if="order.openId || order.returnUrl">
            <div class="k">openId / returnUrl</div>
            <div class="v mono">{{ order.openId || '—' }} · {{ order.returnUrl || '—' }}</div>
          </div>
        </div>
      </div>

      <!-- 事件 / 回调 / 告警 -->
      <div class="drawer-section">
        <div class="drawer-section-title">
          链路记录
          <div class="pill-tabs" style="margin-left:auto">
            <button class="pill-tab" :class="{ active: tab === 'events' }" @click="tab = 'events'">出站事件 {{ detail.events.length }}</button>
            <button class="pill-tab" :class="{ active: tab === 'notifies' }" @click="tab = 'notifies'">回调通知 {{ detail.notifies.length }}</button>
            <button class="pill-tab" :class="{ active: tab === 'alerts' }" @click="tab = 'alerts'">告警 {{ detail.alerts.length }}</button>
          </div>
        </div>

        <template v-if="tab === 'events'">
          <div v-if="detail.events.length" class="timeline">
            <div v-for="ev in detail.events" :key="ev.eventId" class="timeline-item">
              <div class="timeline-head">
                <b>{{ EVENT_TYPE_LABEL[ev.eventType] || ev.eventType }}</b>
                <span class="badge" :class="ev.status === 'PUSHED' || ev.status === 'DELIVERED' ? 'badge-success' : ev.status === 'FAILED' || ev.status === 'DEAD' ? 'badge-danger' : 'badge-muted'">{{ ev.status }}</span>
                <span class="muted">{{ fmtTime(ev.occurredAt) }}</span>
                <span class="muted mono" style="font-size:11px">#{{ ev.sequence }}</span>
              </div>
              <div v-if="ev.lastError" class="muted" style="color:var(--danger)">最近错误：{{ ev.lastError }}</div>
              <details class="detail-code" style="margin-top:4px">
                <summary>payload</summary>
                <pre class="code-box">{{ prettyJson(ev.payload) }}</pre>
              </details>
            </div>
          </div>
          <div v-else class="empty-state" style="padding:16px;border:1px dashed var(--line);border-radius:10px">暂无出站事件</div>
        </template>

        <template v-else-if="tab === 'notifies'">
          <div v-if="detail.notifies.length">
            <div v-for="n in detail.notifies" :key="n.dedupeKey" class="card card-pad" style="margin-bottom:8px">
              <div class="flex gap-8 wrap" style="margin-bottom:6px">
                <Badge tone="info">{{ CHANNEL_LABEL[n.channel] || n.channel }}</Badge>
                <span class="badge" :class="n.verifyResult === 'PASS' || n.verifyResult === 'OK' ? 'badge-success' : 'badge-warn'">验签 {{ n.verifyResult || '—' }}</span>
                <span class="badge" :class="n.processStatus === 'SUCCESS' || n.processStatus === 'DONE' ? 'badge-success' : 'badge-muted'">处理 {{ n.processStatus || '—' }}</span>
                <span class="muted" style="font-size:12px">{{ n.eventType || n.eventId }}</span>
                <span class="muted" style="font-size:12px;margin-left:auto">{{ fmtTime(n.receivedAt) }}</span>
              </div>
              <div v-if="n.note" class="muted" style="font-size:12px">{{ n.note }}</div>
              <details class="detail-code" style="margin-top:4px">
                <summary>原始回调报文</summary>
                <pre class="code-box">{{ n.rawBody }}</pre>
              </details>
            </div>
          </div>
          <div v-else class="empty-state" style="padding:16px;border:1px dashed var(--line);border-radius:10px">暂无回调记录</div>
        </template>

        <template v-else>
          <div v-if="detail.alerts.length">
            <div v-for="a in detail.alerts" :key="a.alertId" class="alert-row">
              <span class="sev" :class="`sev-${a.severity}`">{{ a.severity }}</span>
              <div class="grow">
                <div><b>{{ a.alertType }}</b> · {{ a.summary }}</div>
                <div class="muted" style="font-size:12px">{{ fmtTime(a.createdAt) }}</div>
              </div>
            </div>
          </div>
          <div v-else class="empty-state" style="padding:16px;border:1px dashed var(--line);border-radius:10px">暂无告警</div>
        </template>
      </div>
    </template>
  </Drawer>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { api } from '../api'
import { toast } from '../toast'
import {
  CHANNEL_LABEL, EVENT_TYPE_LABEL, NEXT_ACTION_LABEL, SCENE_LABEL, STATUS_LABEL,
  fmtTime, prettyJson, toCents, yuan, yuanPlain
} from '../utils'
import Badge from './Badge.vue'
import Drawer from './Drawer.vue'
import CopyBtn from './CopyBtn.vue'

const props = defineProps({ outTradeNo: { type: String, required: true } })
const emit = defineEmits(['close', 'updated'])

const detail = ref(null)
const loading = ref(false)
const error = ref('')
const busy = ref('')
const lastAction = ref('')
const tab = ref('events')
const refundForm = reactive({ show: false, amountYuan: '', reason: '控制台退款', submitting: false, error: '' })
let pollTimer = null

const order = computed(() => detail.value?.order || null)
const remaining = computed(() => {
  if (!order.value) return 0
  return Math.max(0, order.value.paidAmount - order.value.refundedAmount)
})
const canClose = computed(() => order.value && ['INIT', 'PAYING'].includes(order.value.status))
const canRefund = computed(() => order.value && order.value.paidAmount > 0
  && ['PAID', 'REFUNDING'].includes(order.value.status) && remaining.value > 0)
const canMockPay = computed(() => order.value && ['INIT', 'PAYING'].includes(order.value.status))
const isMock = computed(() => order.value && (order.value.channelMode === 'MOCK' || order.value.channelParams?._cashierUrl))
const isSandbox = computed(() => order.value && order.value.channelMode === 'SANDBOX'
  && ['INIT', 'PAYING'].includes(order.value.status))
const orderStr = computed(() => order.value?.channelParams?.orderStr || '')
const formHtml = computed(() => order.value?.channelParams?.formHtml || '')
const qrValue = computed(() => order.value?.channelParams?.qrCode || order.value?.channelParams?.codeUrl || '')
const redirectValue = computed(() => order.value?.channelParams?.redirectUrl || order.value?.channelParams?.h5Url || '')
const hasParams = computed(() => order.value?.channelParams && Object.keys(order.value.channelParams).length > 0)
const otherParams = computed(() => {
  const p = order.value?.channelParams || {}
  const skip = new Set(['orderStr', 'formHtml', 'qrCode', 'codeUrl', 'redirectUrl', 'h5Url'])
  return Object.entries(p).filter(([k]) => !skip.has(k)).map(([k, v]) => [k, typeof v === 'object' ? JSON.stringify(v) : String(v)])
})
const polling = computed(() => order.value && order.value.channelMode !== 'MOCK'
  && ['INIT', 'PAYING'].includes(order.value.status))

function qrUrl(text) {
  return `/api/qr.png?text=${encodeURIComponent(text)}&size=220`
}

function openFormHtml(html) {
  const w = window.open('', '_blank')
  if (!w) {
    toast('浏览器拦截了新窗口，请允许弹窗后重试', 'warn')
    return
  }
  w.document.open()
  w.document.write(html)
  w.document.close()
}

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    detail.value = await api(`/orders/${encodeURIComponent(props.outTradeNo)}`)
    error.value = ''
    schedulePoll()
  } catch (e) {
    error.value = e.message || '加载失败'
  } finally {
    loading.value = false
  }
}

function schedulePoll() {
  clearInterval(pollTimer)
  pollTimer = null
  if (polling.value) {
    pollTimer = setInterval(() => load(true), 4000)
  }
}

function afterChange(msg) {
  lastAction.value = msg
  emit('updated')
  return load(true)
}

async function refreshQuery() {
  busy.value = 'query'
  try {
    const data = await api(`/orders/${encodeURIComponent(props.outTradeNo)}/query`, { method: 'POST', params: { refresh: true } })
    if (data.stale) {
      toast(`渠道查单未返回结果，当前为本地状态：${STATUS_LABEL[data.payment.status] || data.payment.status}`, 'warn', '刷新查单')
    } else {
      toast(`查单完成，订单状态：${STATUS_LABEL[data.payment.status] || data.payment.status}`, 'success', '刷新查单')
    }
    await afterChange(`最近查询 ${fmtTime(data.queriedAt)}`)
  } catch (e) {
    toast(e.message, 'error', '刷新查单失败')
  } finally {
    busy.value = ''
  }
}

async function syncOrder() {
  busy.value = 'sync'
  try {
    const data = await api(`/orders/${encodeURIComponent(props.outTradeNo)}/sync`, { method: 'POST' })
    const msg = data.changed
      ? `状态已由 ${STATUS_LABEL[data.previousStatus] || data.previousStatus} 更新为 ${STATUS_LABEL[data.payment.status] || data.payment.status}`
      : `已同步，状态无变化（${STATUS_LABEL[data.payment.status] || data.payment.status}）`
    toast(msg, data.changed ? 'success' : 'info', '强制同步')
    await afterChange(msg)
  } catch (e) {
    toast(e.message, 'error', '强制同步失败')
  } finally {
    busy.value = ''
  }
}

async function closeOrder() {
  if (!window.confirm(`确认关闭订单 ${props.outTradeNo}？关单前会先向渠道确认是否已支付。`)) return
  busy.value = 'close'
  try {
    const data = await api(`/orders/${encodeURIComponent(props.outTradeNo)}/close`, { method: 'POST', body: { reason: 'CONSOLE_CLOSE' } })
    toast(data.closed ? '订单已关闭' : '订单此前已关闭', data.closed ? 'success' : 'info', '关闭订单')
    await afterChange(data.closed ? '订单已关闭' : '订单此前已关闭')
  } catch (e) {
    toast(e.message, 'error', '关闭订单失败')
  } finally {
    busy.value = ''
  }
}

async function mockAction(action) {
  const labels = {
    PAY_SUCCESS: '模拟支付成功',
    PAY_SUCCESS_NO_NOTIFY: '支付成功但不发回调',
    PAY_SUCCESS_DUPLICATE: '连续投递 3 次回调',
    PAY_SUCCESS_AFTER_CLOSE: '关单后补发成功回调',
    PAY_FAIL: '用户放弃支付'
  }
  if (!window.confirm(`执行「${labels[action] || action}」？（仅 MOCK 渠道，不产生真实资金）`)) return
  busy.value = 'mock'
  try {
    const data = await api('/mock/action', {
      method: 'POST',
      body: { channel: order.value.channel, outTradeNo: order.value.outTradeNo, amount: String(order.value.amount), scene: order.value.scene, action }
    })
    toast(`${data.message}${data.notifySent ? `（已投递回调 ${data.notifySent} 次）` : ''}`, 'success', '模拟收银台')
    await new Promise(r => setTimeout(r, 450))
    await afterChange(`模拟动作：${labels[action] || action}`)
  } catch (e) {
    toast(e.message, 'error', '模拟动作失败')
  } finally {
    busy.value = ''
  }
}

async function mockRefundFail() {
  if (!window.confirm('确认将 MOCK 渠道下一次退款设置为失败？')) return
  try {
    const data = await api('/mock/refund-fail', { method: 'POST', params: { channel: order.value.channel } })
    toast(data.message || '已设置下一次退款失败', 'info', '模拟渠道')
  } catch (e) {
    toast(e.message, 'error', '设置失败')
  }
}

function openRefundForm() {
  refundForm.show = true
  refundForm.amountYuan = yuanPlain(remaining.value)
  refundForm.reason = '控制台退款'
  refundForm.error = ''
}

async function submitRefund() {
  refundForm.error = ''
  const cents = toCents(refundForm.amountYuan)
  if (!Number.isFinite(cents) || cents <= 0) {
    refundForm.error = '请输入大于 0 的退款金额（元，最多两位小数）'
    return
  }
  if (cents > remaining.value) {
    refundForm.error = `退款金额超过剩余可退金额 ${yuan(remaining.value)}`
    return
  }
  refundForm.submitting = true
  try {
    const data = await api('/refunds', {
      method: 'POST',
      body: { outTradeNo: order.value.outTradeNo, refundAmount: cents, reason: refundForm.reason || '控制台退款' }
    })
    const st = data.refund?.status
    toast(`${yuan(cents)} 退款单 ${data.refund?.outRefundNo} 状态：${STATUS_LABEL[st] || st}`,
      st === 'SUCCESS' ? 'success' : st === 'FAIL' ? 'error' : 'info', '发起退款')
    refundForm.show = false
    await new Promise(r => setTimeout(r, 350))
    await afterChange(`已发起退款 ${yuan(cents)}`)
  } catch (e) {
    refundForm.error = e.message || '退款失败'
  } finally {
    refundForm.submitting = false
  }
}

async function queryRefund(outRefundNo) {
  busy.value = 'refund-query'
  try {
    const data = await api(`/refunds/${encodeURIComponent(outRefundNo)}/query`, { method: 'POST', params: { refresh: true } })
    toast(`退款单 ${outRefundNo} 当前状态：${STATUS_LABEL[data.refund.status] || data.refund.status}`, 'info', '刷新退款')
    await afterChange('退款状态已刷新')
  } catch (e) {
    toast(e.message, 'error', '刷新退款失败')
  } finally {
    busy.value = ''
  }
}

async function retryRefund(outRefundNo) {
  if (!window.confirm(`确认重试退款单 ${outRefundNo}？`)) return
  busy.value = 'refund-retry'
  try {
    const data = await api(`/refunds/${encodeURIComponent(outRefundNo)}/retry`, { method: 'POST' })
    toast(`重试完成，状态：${STATUS_LABEL[data.refund.status] || data.refund.status}（第 ${data.attemptCount} 次尝试）`,
      data.refund.status === 'SUCCESS' ? 'success' : 'info', '重试退款')
    await new Promise(r => setTimeout(r, 300))
    await afterChange('退款重试已提交')
  } catch (e) {
    toast(e.message, 'error', '重试退款失败')
  } finally {
    busy.value = ''
  }
}

onMounted(() => load())
onUnmounted(() => clearInterval(pollTimer))
</script>
