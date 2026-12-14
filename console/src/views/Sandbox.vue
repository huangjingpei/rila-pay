<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">测试与沙箱</h1>
        <div class="page-desc">所有验证场景集中在这里：支付宝沙箱下单、MOCK 渠道一键闭环（多次下单 → 支付 → 全额/部分退款 → 关单 → 资金汇总），以及今日对账验证。</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="$router.push('/orders')">交易订单</button>
        <button class="btn" @click="$router.push('/ledger')">资金明细</button>
      </div>
    </div>

    <!-- 渠道模式概览 -->
    <div v-if="channels.length" class="grid grid-2" style="margin-bottom:16px">
      <div v-for="c in channels" :key="c.channel" class="card card-pad">
        <div class="flex gap-8 wrap" style="margin-bottom:6px">
          <b>{{ CHANNEL_LABEL[c.channel] || c.channel }}</b>
          <Badge kind="mode" :value="c.mode" />
          <span class="muted" style="font-size:12px">{{ MODE_META[c.mode]?.hint }}</span>
        </div>
        <div class="hint">{{ c.message || c.reasonMessage }}</div>
      </div>
    </div>

    <div class="grid grid-2" style="margin-bottom:16px">
      <!-- 支付宝沙箱 -->
      <div class="card">
        <div class="card-head">
          <div>
            <div class="card-title">支付宝沙箱 APP 支付（0.10 元）</div>
            <div class="card-sub">真实走支付宝沙箱网关与签名，资金虚拟</div>
          </div>
          <Badge kind="mode" :value="alipayMode" />
        </div>
        <div class="card-body">
          <ol class="hint" style="margin:0 0 14px;padding-left:18px;line-height:2">
            <li>点下方按钮创建一笔 0.10 元沙箱 APP 订单，服务端本地签名生成 <span class="code-inline">orderStr</span>。</li>
            <li>手机上需安装「<b>支付宝客户端沙箱版</b>」，并用开放平台控制台里的<b>沙箱买家账号</b>登录（正式版支付宝无法登录沙箱账号）。</li>
            <li>在 Rilapay Android App（已切沙箱 SDK 环境）中用该订单拉起收银台并付款。</li>
            <li>支付完成后回到订单详情，状态会自动轮询为 <b>PAID</b>，也可点「刷新查单」。</li>
            <li>在订单详情里发起<b>全额 / 部分退款</b>，再在「资金明细」查看实收、已退与净入账。</li>
          </ol>
          <div class="flex gap-8 wrap">
            <button class="btn btn-primary" :disabled="creatingSandbox" @click="createSandboxOrder">
              <span v-if="creatingSandbox" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
              创建 0.10 元沙箱 APP 订单
            </button>
            <button class="btn" :disabled="creatingSandbox" @click="createSandboxOrder('NATIVE')">创建 0.10 元沙箱扫码订单</button>
          </div>
          <div v-if="sandboxOrder" class="notice notice-success" style="margin-top:12px">
            <div class="grow">
              <div>已创建订单 <b class="mono">{{ sandboxOrder.outTradeNo }}</b> · {{ yuan(sandboxOrder.amount) }} · <Badge kind="status" :value="sandboxOrder.status" /></div>
              <div class="muted" style="font-size:12px;margin-top:2px">
                nextAction={{ sandboxOrder.nextAction }}，channelParams 含 {{ Object.keys(sandboxOrder.channelParams || {}).join(', ') || '无' }}
              </div>
            </div>
            <button class="btn btn-sm btn-primary" @click="$router.push({ path: '/orders', query: { order: sandboxOrder.outTradeNo } })">打开订单</button>
          </div>
          <div v-if="sandboxError" class="form-error" style="margin-top:10px">{{ sandboxError }}</div>
          <div v-if="alipayMode !== 'SANDBOX'" class="notice notice-warn" style="margin-top:12px">
            <div>当前 ALIPAY 渠道模式为 <b>{{ alipayMode }}</b>，不是 SANDBOX：下单会走对应模式的真实网关/模拟渠道，请确认环境后再操作。</div>
          </div>
        </div>
      </div>

      <!-- 批量下单 -->
      <div class="card">
        <div class="card-head">
          <div>
            <div class="card-title">批量创建测试订单</div>
            <div class="card-sub">一次创建 1 ~ 20 笔任意渠道/场景订单</div>
          </div>
        </div>
        <div class="card-body">
          <div class="form-grid">
            <div class="field">
              <label>渠道</label>
              <select v-model="batch.channel" class="input" @change="onBatchChannelChange">
                <option v-for="c in channels" :key="c.channel" :value="c.channel">{{ CHANNEL_LABEL[c.channel] }}（{{ c.mode }}）</option>
              </select>
            </div>
            <div class="field">
              <label>场景</label>
              <select v-model="batch.scene" class="input">
                <option v-for="s in batchScenes" :key="s.scene" :value="s.scene" :disabled="!s.available">
                  {{ SCENE_LABEL[s.scene] }}{{ s.available ? '' : '（不可用）' }}
                </option>
              </select>
            </div>
            <div class="field">
              <label>数量</label>
              <input v-model.number="batch.count" class="input" type="number" min="1" max="20" />
            </div>
            <div class="field">
              <label>每笔金额（元）</label>
              <input v-model="batch.amountYuan" class="input" type="number" min="0.01" step="0.01" />
            </div>
            <div class="field span-2">
              <label>商品标题前缀</label>
              <input v-model.trim="batch.subjectPrefix" class="input" maxlength="50" />
            </div>
          </div>
          <div class="flex gap-8" style="margin-top:14px">
            <button class="btn btn-primary" :disabled="batch.submitting" @click="submitBatch">
              <span v-if="batch.submitting" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
              批量下单
            </button>
          </div>
          <div v-if="batch.error" class="form-error" style="margin-top:10px">{{ batch.error }}</div>
          <div v-if="batch.result" style="margin-top:12px">
            <div class="notice" :class="batch.result.failedCount ? 'notice-warn' : 'notice-success'" style="margin-bottom:8px">
              <div>成功 <b>{{ batch.result.successCount }}</b> 笔，失败 <b>{{ batch.result.failedCount }}</b> 笔。</div>
            </div>
            <div class="flex gap-6 wrap">
              <button v-for="item in batch.result.items.filter(i => i.success)" :key="item.order.outTradeNo"
                      class="btn btn-sm mono" @click="$router.push({ path: '/orders', query: { order: item.order.outTradeNo } })">
                {{ item.order.outTradeNo }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- MOCK 一键闭环 -->
    <div class="card" style="margin-bottom:16px">
      <div class="card-head">
        <div>
          <div class="card-title">MOCK 渠道一键闭环测试（不产生真实资金）</div>
          <div class="card-sub">验证完整业务链路：多次下单 → 模拟支付回调 → 第 1 笔全额退款 → 第 2 笔部分退款（分两次退完）→ 新订单关单 → 资金汇总</div>
        </div>
        <Badge kind="mode" value="MOCK" />
      </div>
      <div class="card-body">
        <div class="filters" style="margin-bottom:12px">
          <div class="field">
            <label>订单笔数（2 ~ 10）</label>
            <input v-model.number="suite.count" class="input" type="number" min="2" max="10" :disabled="suite.running" />
          </div>
          <div class="field">
            <label>每笔金额（元）</label>
            <input v-model="suite.amountYuan" class="input" type="number" min="0.02" step="0.01" :disabled="suite.running" />
          </div>
          <button class="btn btn-primary" :disabled="suite.running" @click="runMockSuite">
            <span v-if="suite.running" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
            {{ suite.running ? '执行中…' : '运行一键闭环测试' }}
          </button>
          <button class="btn" :disabled="suite.running" @click="runReconCheck">
            <span v-if="recon.running" class="spinner" style="width:12px;height:12px"></span>
            对今日 MOCK 账单发起对账
          </button>
        </div>
        <div class="hint" style="margin-bottom:12px">
          说明：该测试走 <b>WECHAT MOCK</b> 渠道（未配置真实微信商户号时自动回落），模拟平台会按真实结构签名并回调本系统；
          与支付宝沙箱互不影响。执行过程中会真实写入订单、退款、事件与告警记录，可在订单/退款/资金明细/对账中心查看。
        </div>

        <div v-if="recon.task" class="notice" :class="recon.task.diffCount ? 'notice-warn' : 'notice-success'" style="margin-bottom:12px">
          <div>
            对账任务 <b class="mono">{{ recon.task.taskId }}</b>（{{ recon.task.billDate }} · {{ recon.task.channel }}）：
            状态 <b>{{ recon.task.status }}</b>，渠道 {{ recon.task.channelCount }} 笔 / 本地 {{ recon.task.localCount }} 笔 /
            匹配 {{ recon.task.matchedCount }} / 差异 {{ recon.task.diffCount }}。
            <button class="link-btn" @click="$router.push({ path: '/recon' })">去对账中心查看</button>
          </div>
        </div>

        <div v-if="suite.logs.length" ref="logBox" class="code-box" style="max-height:260px;font-size:12px;margin-bottom:12px">
          <div v-for="(l, i) in suite.logs" :key="i" :style="{ color: l.type === 'error' ? '#f87171' : l.type === 'success' ? '#34d399' : l.type === 'step' ? '#93c5fd' : '#e2e8f0' }">
            [{{ l.time }}] {{ l.text }}
          </div>
        </div>

        <div v-if="suite.result" class="grid grid-4" style="margin-bottom:12px">
          <div class="strip-item"><div class="k">本次后累计实收</div><div class="v" style="color:var(--success)">{{ yuan(suite.result.funds.paidAmount) }}</div></div>
          <div class="strip-item"><div class="k">累计已退</div><div class="v" style="color:var(--warn)">{{ yuan(suite.result.funds.refundedAmount) }}</div></div>
          <div class="strip-item"><div class="k">净入账</div><div class="v">{{ yuan(suite.result.funds.netAmount) }}</div></div>
          <div class="strip-item"><div class="k">订单总数</div><div class="v">{{ suite.result.funds.orderCount }}</div></div>
        </div>
        <div v-if="suite.result?.orders?.length" class="table-wrap card" style="overflow:hidden">
          <table class="table">
            <thead>
              <tr><th>订单号</th><th>商品</th><th>金额</th><th>已退</th><th>状态</th><th>渠道交易号</th><th>操作</th></tr>
            </thead>
            <tbody>
              <tr v-for="o in suite.result.orders" :key="o.outTradeNo">
                <td class="mono nowrap">{{ o.outTradeNo }}</td>
                <td>{{ o.subject }}</td>
                <td class="amount">{{ yuan(o.amount) }}</td>
                <td class="amount" style="color:var(--warn)">{{ yuan(o.refundedAmount) }}</td>
                <td><Badge kind="status" :value="o.status" /></td>
                <td class="mono" style="font-size:11.5px">{{ o.channelTradeNo || '—' }}</td>
                <td><button class="btn btn-sm" @click="$router.push({ path: '/orders', query: { order: o.outTradeNo } })">详情</button></td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- 当前沙箱/模拟资金摘要 -->
    <div v-if="overview" class="card card-pad">
      <div class="flex gap-12 wrap" style="align-items:center">
        <div class="grow">
          <div style="font-weight:650;margin-bottom:4px">当前资金摘要</div>
          <div class="muted" style="font-size:12.5px">
            实收 {{ yuan(overview.funds.paidAmount) }} · 已退 {{ yuan(overview.funds.refundedAmount) }} · 净入账 {{ yuan(overview.funds.netAmount) }}
            · 订单 {{ overview.funds.orderCount }} 笔（已支付 {{ overview.funds.paidOrderCount }}）
          </div>
        </div>
        <button class="btn btn-sm" @click="loadOverview">刷新摘要</button>
        <button class="btn btn-sm btn-primary" @click="$router.push('/ledger')">查看资金明细</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { api } from '../api'
import { toast } from '../toast'
import {
  CHANNEL_LABEL, MODE_META, SCENE_LABEL, STATUS_LABEL, fmtShortTime, todayStr, toCents, yuan
} from '../utils'
import Badge from '../components/Badge.vue'

const capabilities = ref([])
const overview = ref(null)
const creatingSandbox = ref(false)
const sandboxOrder = ref(null)
const sandboxError = ref('')

const batch = reactive({
  channel: 'WECHAT', scene: 'APP', count: 3, amountYuan: '0.10', subjectPrefix: 'Rilapay 联调商品',
  submitting: false, error: '', result: null
})
const suite = reactive({ count: 3, amountYuan: '0.10', running: false, logs: [], result: null })
const recon = reactive({ running: false, task: null })

const channels = computed(() => (capabilities.value.channels || []).map(c => ({
  channel: c.channel,
  mode: c.mode,
  message: c.reasonMessage
})))
const alipayMode = computed(() => channels.value.find(c => c.channel === 'ALIPAY')?.mode || 'UNKNOWN')
const batchScenes = computed(() => capabilities.value.channels?.find(c => c.channel === batch.channel)?.scenes || [])

function onBatchChannelChange() {
  const cap = capabilities.value.channels?.find(c => c.channel === batch.channel)
  const scenes = cap?.scenes || []
  const cur = scenes.find(s => s.scene === batch.scene)
  if (!cur || !cur.available) {
    const first = scenes.find(s => s.available)
    if (first) batch.scene = first.scene
  }
}

async function loadOverview() {
  try {
    overview.value = await api('/overview')
  } catch (e) {
    /* ignore */
  }
}

async function loadCapabilities() {
  try {
    capabilities.value = await api('/capabilities')
  } catch (e) {
    capabilities.value = { channels: [] }
  }
}

async function createSandboxOrder(scene = 'APP') {
  sandboxError.value = ''
  creatingSandbox.value = true
  try {
    const data = await api('/orders', {
      method: 'POST',
      body: {
        channel: 'ALIPAY',
        scene,
        amount: 10,
        subject: scene === 'NATIVE' ? 'Rilapay 沙箱扫码联调' : 'Rilapay 沙箱联调商品',
        expireMinutes: 15
      }
    })
    sandboxOrder.value = data.order
    toast(`沙箱订单已创建：${data.order.outTradeNo}`, 'success', '支付宝沙箱')
    loadOverview()
  } catch (e) {
    sandboxError.value = e.message || '创建失败'
    toast(e.message, 'error', '创建沙箱订单失败')
  } finally {
    creatingSandbox.value = false
  }
}

async function submitBatch() {
  batch.error = ''
  batch.result = null
  const cents = toCents(batch.amountYuan)
  if (!Number.isFinite(cents) || cents <= 0) {
    batch.error = '请输入大于 0 的金额'
    return
  }
  const count = Number(batch.count)
  if (!Number.isInteger(count) || count < 1 || count > 20) {
    batch.error = '数量必须为 1 ~ 20 的整数'
    return
  }
  batch.submitting = true
  try {
    batch.result = await api('/orders/batch', {
      method: 'POST',
      body: {
        channel: batch.channel,
        scene: batch.scene,
        count,
        amount: cents,
        subjectPrefix: batch.subjectPrefix || 'Rilapay 联调商品',
        expireMinutes: 15
      }
    })
    toast(`批量下单完成：成功 ${batch.result.successCount} 笔`, batch.result.failedCount ? 'warn' : 'success')
    loadOverview()
  } catch (e) {
    batch.error = e.message || '批量下单失败'
  } finally {
    batch.submitting = false
  }
}

const sleep = (ms) => new Promise(resolve => setTimeout(resolve, ms))

const logBox = ref(null)
function log(text, type = 'info') {
  const d = new Date()
  const t = [d.getHours(), d.getMinutes(), d.getSeconds()].map(n => String(n).padStart(2, '0')).join(':')
  suite.logs.push({ time: t, text, type })
  nextTick(() => {
    if (logBox.value) logBox.value.scrollTop = logBox.value.scrollHeight
  })
}

async function waitOrder(no, predicate, timeoutMs = 5000) {
  const start = Date.now()
  let last = null
  while (Date.now() - start < timeoutMs) {
    const data = await api(`/orders/${encodeURIComponent(no)}`)
    last = data.order
    if (predicate(last)) return last
    await sleep(250)
  }
  return last
}

async function refundAndWait(no, cents, label) {
  const data = await api('/refunds', {
    method: 'POST',
    body: { outTradeNo: no, refundAmount: cents, reason: label || 'MOCK 闭环测试' }
  })
  const refundNo = data.refund.outRefundNo
  let status = data.refund.status
  if (status !== 'SUCCESS' && status !== 'FAIL') {
    const deadline = Date.now() + 4000
    while (Date.now() < deadline) {
      await sleep(250)
      const d = await api(`/orders/${encodeURIComponent(no)}`)
      const r = (d.refunds || []).find(x => x.outRefundNo === refundNo)
      if (r) {
        status = r.status
        if (status === 'SUCCESS' || status === 'FAIL') break
      }
    }
  }
  return { outRefundNo: refundNo, status }
}

async function runMockSuite() {
  if (suite.running) return
  suite.logs = []
  suite.result = null
  const count = Number(suite.count)
  const cents = toCents(suite.amountYuan)
  if (!Number.isInteger(count) || count < 2 || count > 10) {
    toast('订单笔数需为 2 ~ 10', 'warn')
    return
  }
  if (!Number.isFinite(cents) || cents < 2) {
    toast('每笔金额至少 0.02 元（为了演示部分退款）', 'warn')
    return
  }
  const wechat = channels.value.find(c => c.channel === 'WECHAT')
  if (!wechat || wechat.mode !== 'MOCK') {
    if (!window.confirm(`当前 WECHAT 渠道模式为 ${wechat?.mode || '未知'}，不是 MOCK。一键闭环只会操作 MOCK 渠道，是否继续？`)) return
  }
  suite.running = true
  try {
    log(`[1/6] 批量创建 ${count} 笔 WECHAT APP 订单，每笔 ${yuan(cents)}`, 'step')
    const created = await api('/orders/batch', {
      method: 'POST',
      body: {
        channel: 'WECHAT', scene: 'APP', count, amount: cents,
        subjectPrefix: 'MOCK 闭环测试', expireMinutes: 15
      }
    })
    const orders = created.items.filter(i => i.success).map(i => i.order)
    log(`      创建成功 ${created.successCount} 笔，失败 ${created.failedCount} 笔`)
    orders.forEach(o => log(`      · ${o.outTradeNo}  ${yuan(o.amount)}  ${STATUS_LABEL[o.status] || o.status}`))
    if (!orders.length) throw new Error('没有成功创建的订单：' + (created.items[0]?.message || ''))
    await sleep(300)

    log('[2/6] 逐笔模拟支付成功（模拟平台签名回调 → 本地状态变 PAID）', 'step')
    const paidOrders = []
    for (const o of orders) {
      const res = await api('/mock/action', {
        method: 'POST',
        body: { channel: 'WECHAT', outTradeNo: o.outTradeNo, amount: String(o.amount), scene: 'APP', action: 'PAY_SUCCESS' }
      })
      const paid = await waitOrder(o.outTradeNo, x => x.status === 'PAID', 5000)
      log(`      ${o.outTradeNo} → ${res.message}，本地状态 ${STATUS_LABEL[paid.status] || paid.status}${paid.channelTradeNo ? '，渠道单号 ' + paid.channelTradeNo : ''}`,
        paid.status === 'PAID' ? 'success' : 'error')
      if (paid.status !== 'PAID') throw new Error(`订单 ${o.outTradeNo} 未变为 PAID（当前 ${paid.status}）`)
      paidOrders.push(paid)
      await sleep(250)
    }

    log('[3/6] 对第 1 笔订单发起全额退款', 'step')
    const first = paidOrders[0]
    const full = await refundAndWait(first.outTradeNo, first.paidAmount, 'MOCK 闭环测试-全额退款')
    const firstAfter = await waitOrder(first.outTradeNo, x => x.status === 'REFUNDED', 4000)
    log(`      ${first.outTradeNo} 退款单 ${full.outRefundNo} → ${STATUS_LABEL[full.status] || full.status}，订单状态 ${STATUS_LABEL[firstAfter.status] || firstAfter.status}，已退 ${yuan(firstAfter.refundedAmount)}`,
      full.status === 'SUCCESS' ? 'success' : 'error')
    if (full.status !== 'SUCCESS') throw new Error(`第 1 笔全额退款未成功：${full.status}`)
    await sleep(250)

    if (paidOrders.length > 1) {
      const second = paidOrders[1]
      const part1 = Math.floor(second.paidAmount / 2)
      const part2 = second.paidAmount - part1
      log(`[4/6] 对第 2 笔订单 ${second.outTradeNo} 分两次部分退款：先 ${yuan(part1)}，再 ${yuan(part2)}`, 'step')
      const r1 = await refundAndWait(second.outTradeNo, part1, 'MOCK 闭环测试-部分退款 1')
      const mid = await waitOrder(second.outTradeNo, x => x.refundedAmount >= part1, 4000)
      log(`      第 1 次退款 ${r1.outRefundNo} → ${STATUS_LABEL[r1.status] || r1.status}；订单状态 ${STATUS_LABEL[mid.status] || mid.status}，已退 ${yuan(mid.refundedAmount)}`,
        r1.status === 'SUCCESS' ? 'success' : 'error')
      if (r1.status !== 'SUCCESS') throw new Error(`部分退款 1 未成功：${r1.status}`)
      await sleep(250)
      const r2 = await refundAndWait(second.outTradeNo, part2, 'MOCK 闭环测试-部分退款 2')
      const end = await waitOrder(second.outTradeNo, x => x.status === 'REFUNDED', 4000)
      log(`      第 2 次退款 ${r2.outRefundNo} → ${STATUS_LABEL[r2.status] || r2.status}；订单状态 ${STATUS_LABEL[end.status] || end.status}，已退 ${yuan(end.refundedAmount)}`,
        r2.status === 'SUCCESS' ? 'success' : 'error')
      if (r2.status !== 'SUCCESS') throw new Error(`部分退款 2 未成功：${r2.status}`)
      await sleep(250)
    }

    log('[5/6] 额外创建 1 笔不支付订单并关闭（验证关单流程）', 'step')
    const extra = await api('/orders', {
      method: 'POST',
      body: { channel: 'WECHAT', scene: 'APP', amount: cents, subject: 'MOCK 关单测试', expireMinutes: 15 }
    })
    const extraNo = extra.order.outTradeNo
    const closedRes = await api(`/orders/${encodeURIComponent(extraNo)}/close`, { method: 'POST', body: { reason: 'MOCK_TEST_CLOSE' } })
    const closed = await waitOrder(extraNo, x => x.status === 'CLOSED', 3000)
    log(`      ${extraNo} → ${closedRes.closed ? '已关闭' : '此前已关闭'}，状态 ${STATUS_LABEL[closed.status] || closed.status}`, 'success')
    await sleep(250)

    log('[6/6] 汇总订单与资金明细', 'step')
    const ov = await api('/overview')
    const allNos = [...paidOrders.map(o => o.outTradeNo), extraNo]
    const details = await Promise.all(allNos.map(no => api(`/orders/${encodeURIComponent(no)}`).then(d => d.order)))
    suite.result = { funds: ov.funds, orders: details }
    overview.value = ov
    log(`      完成：订单 ${details.length} 笔；累计实收 ${yuan(ov.funds.paidAmount)}，累计已退 ${yuan(ov.funds.refundedAmount)}，净入账 ${yuan(ov.funds.netAmount)}`, 'success')
    toast('MOCK 一键闭环测试完成，可在订单/退款/资金明细查看结果', 'success', '测试完成')
  } catch (e) {
    log(`执行中断：${e.message || e}`, 'error')
    toast(e.message || '测试中断', 'error', '一键闭环测试')
  } finally {
    suite.running = false
  }
}

async function runReconCheck() {
  if (recon.running) return
  recon.running = true
  recon.task = null
  try {
    const date = todayStr()
    let task = await api('/recons', {
      method: 'POST',
      body: { billDate: date, channel: 'WECHAT', billType: 'TRADE', force: true }
    })
    log(`[对账] 已创建 WECHAT ${date} 对账任务 ${task.taskId}，等待执行…`, 'step')
    const deadline = Date.now() + 10000
    while (task.status === 'RUNNING' && Date.now() < deadline) {
      await sleep(400)
      task = await api(`/recons/${encodeURIComponent(task.taskId)}`)
    }
    recon.task = task
    if (task.status === 'SUCCESS') {
      log(`[对账] 任务完成：渠道 ${task.channelCount} 笔 / 本地 ${task.localCount} 笔 / 匹配 ${task.matchedCount} / 差异 ${task.diffCount}`, task.diffCount ? 'info' : 'success')
      toast(`对账完成：差异 ${task.diffCount} 条`, task.diffCount ? 'warn' : 'success', '对账')
    } else {
      log(`[对账] 任务状态 ${task.status}${task.errorCode ? '（' + task.errorCode + '）' : ''}`, 'error')
      toast(`对账任务状态：${task.status}`, 'warn', '对账')
    }
  } catch (e) {
    log(`[对账] 失败：${e.message || e}`, 'error')
    toast(e.message || '发起对账失败', 'error', '对账')
  } finally {
    recon.running = false
  }
}

onMounted(async () => {
  await Promise.all([loadCapabilities(), loadOverview()])
  onBatchChannelChange()
})
</script>
