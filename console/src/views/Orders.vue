<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">交易订单</h1>
        <div class="page-desc">查询全部支付订单、查看支付参数与回调链路，支持测试下单、批量下单、查单同步、关单与退款。</div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="load()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新
        </button>
        <button class="btn" @click="openBatch">批量下单</button>
        <button class="btn btn-primary" @click="openCreate">新建测试订单</button>
      </div>
    </div>

    <div class="card card-pad" style="margin-bottom:16px">
      <div class="chip-row" style="margin-bottom:12px">
        <button v-for="tab in statusTabs" :key="tab.value" class="chip" :class="{ active: filters.status === tab.value }"
                @click="setStatus(tab.value)">
          {{ tab.label }}
        </button>
      </div>
      <div class="filters">
        <div class="field grow">
          <label>关键词</label>
          <input v-model.trim="filters.keyword" class="input" placeholder="订单号 / 商品 / 渠道交易号" @keyup.enter="search" />
        </div>
        <div class="field">
          <label>渠道</label>
          <select v-model="filters.channel" class="input" @change="search">
            <option value="">全部渠道</option>
            <option v-for="c in capabilities" :key="c.channel" :value="c.channel">{{ CHANNEL_LABEL[c.channel] || c.channel }}</option>
          </select>
        </div>
        <div class="field">
          <label>渠道模式</label>
          <select v-model="filters.mode" class="input" @change="search">
            <option value="">全部模式</option>
            <option value="REAL">真实 REAL</option>
            <option value="SANDBOX">沙箱 SANDBOX</option>
            <option value="MOCK">模拟 MOCK</option>
          </select>
        </div>
        <div class="field">
          <label>场景</label>
          <select v-model="filters.scene" class="input" @change="search">
            <option value="">全部场景</option>
            <option value="APP">APP 支付</option>
            <option value="H5">H5 支付</option>
            <option value="NATIVE">扫码 / 当面付</option>
            <option value="JSAPI">JSAPI</option>
            <option value="MINI_PROGRAM">小程序</option>
          </select>
        </div>
        <div class="field">
          <label>开始日期</label>
          <input v-model="filters.dateFrom" class="input" type="date" @change="search" />
        </div>
        <div class="field">
          <label>结束日期</label>
          <input v-model="filters.dateTo" class="input" type="date" @change="search" />
        </div>
        <button class="btn btn-primary" @click="search">查询</button>
        <button class="btn btn-ghost" @click="reset">重置</button>
      </div>
    </div>

    <div class="card" style="overflow:hidden">
      <div v-if="error" class="notice notice-danger" style="margin:14px">{{ error }}</div>
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>订单号</th>
              <th>商品</th>
              <th>渠道 / 场景</th>
              <th>模式</th>
              <th>金额</th>
              <th>已退</th>
              <th>状态</th>
              <th>创建时间</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !list.length">
              <td colspan="9"><div class="loading-line"><span class="spinner"></span>加载订单…</div></td>
            </tr>
            <tr v-else-if="!list.length">
              <td colspan="9">
                <div class="empty-state">
                  <div class="big">∅</div>
                  没有符合条件的订单，点击右上角「新建测试订单」开始。
                </div>
              </td>
            </tr>
            <tr v-for="o in list" :key="o.outTradeNo" class="clickable" @click="openOrder(o.outTradeNo)">
              <td class="mono nowrap">{{ o.outTradeNo }}</td>
              <td>
                <div style="font-weight:550">{{ o.subject }}</div>
                <div v-if="o.channelTradeNo" class="muted mono" style="font-size:11px">渠道单号 {{ o.channelTradeNo }}</div>
              </td>
              <td class="nowrap">
                {{ CHANNEL_LABEL[o.channel] || o.channel }}
                <div class="muted" style="font-size:11.5px">{{ SCENE_LABEL[o.scene] || o.scene }}</div>
              </td>
              <td><Badge kind="mode" :value="o.channelMode || 'UNKNOWN'" /></td>
              <td class="amount">{{ yuan(o.amount) }}</td>
              <td class="amount" :style="{ color: o.refundedAmount > 0 ? 'var(--warn)' : 'var(--muted-2)' }">
                {{ o.refundedAmount > 0 ? yuan(o.refundedAmount) : '—' }}
              </td>
              <td><Badge kind="status" :value="o.status" /></td>
              <td class="nowrap" style="font-size:12px">{{ fmtTime(o.createdAt) }}</td>
              <td class="nowrap">
                <button class="btn btn-sm" @click.stop="openOrder(o.outTradeNo)">详情</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <Pagination :page-no="pageNo" :page-size="pageSize" :total="total" @change="changePage" />
    </div>

    <!-- 新建测试订单 -->
    <Modal v-if="createModal.show" width="600px" @close="createModal.show = false">
      <template #title>新建测试订单</template>
      <div v-if="createModal.loadingCaps" class="loading-line"><span class="spinner"></span>加载渠道能力…</div>
      <div v-else>
        <div v-if="createModal.error" class="form-error" style="margin-bottom:12px">{{ createModal.error }}</div>
        <div class="form-grid">
          <div class="field">
            <label>支付渠道</label>
            <select v-model="createModal.channel" class="input" @change="onChannelChange">
              <option v-for="c in capabilities" :key="c.channel" :value="c.channel">
                {{ CHANNEL_LABEL[c.channel] || c.channel }}（{{ c.mode }}）
              </option>
            </select>
            <div class="hint">{{ currentChannelHint }}</div>
          </div>
          <div class="field">
            <label>支付场景</label>
            <select v-model="createModal.scene" class="input">
              <option v-for="s in currentScenes" :key="s.scene" :value="s.scene" :disabled="!s.available">
                {{ SCENE_LABEL[s.scene] || s.scene }}{{ s.available ? '' : '（不可用）' }}
              </option>
            </select>
            <div class="hint">{{ currentSceneHint }}</div>
          </div>
          <div class="field">
            <label>金额（元）</label>
            <input v-model="createModal.amountYuan" class="input" type="number" min="0.01" step="0.01" placeholder="0.10" />
            <div class="chip-row" style="margin-top:2px">
              <button v-for="v in ['0.01', '0.10', '1.00']" :key="v" type="button" class="chip"
                      :class="{ active: createModal.amountYuan === v }" @click="createModal.amountYuan = v">￥{{ v }}</button>
            </div>
          </div>
          <div class="field">
            <label>订单有效期（分钟）</label>
            <input v-model.number="createModal.expireMinutes" class="input" type="number" min="5" max="115" step="1" />
            <div class="hint">允许 5 ~ 115 分钟（渠道要求 5 分钟到 2 小时）</div>
          </div>
          <div class="field span-2">
            <label>商品标题</label>
            <input v-model.trim="createModal.subject" class="input" maxlength="60" placeholder="Rilapay 沙箱联调商品" />
            <div class="hint">不能包含 &lt; &gt; ' " &amp; 等特殊字符</div>
          </div>
          <div class="field span-2">
            <label>指定订单号（可选）</label>
            <input v-model.trim="createModal.outTradeNo" class="input mono" maxlength="32" placeholder="留空自动生成（6~32 位字母数字）" />
          </div>
        </div>
        <div v-if="createModal.channel === 'ALIPAY' && currentChannelMode === 'SANDBOX'" class="notice notice-info" style="margin-top:14px">
          <div>
            <b>沙箱渠道</b>：下单会真实请求支付宝沙箱网关（接口与验签真实，资金虚拟）。
            APP 场景需在手机上用「支付宝客户端沙箱版」+ 沙箱买家账号付款；扫码场景会展示沙箱二维码；H5 场景生成沙箱支付表单。
          </div>
        </div>
        <div v-if="currentChannelMode === 'MOCK'" class="notice notice-purple" style="margin-top:14px">
          <div><b>MOCK 渠道</b>：不产生真实资金。下单后可在订单详情里用「模拟收银台」一键完成支付/退款全流程验证。</div>
        </div>
      </div>
      <template #footer>
        <button class="btn" @click="createModal.show = false">取消</button>
        <button class="btn btn-primary" :disabled="createModal.submitting" @click="submitCreate">
          <span v-if="createModal.submitting" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
          下单并预支付
        </button>
      </template>
    </Modal>

    <!-- 批量下单 -->
    <Modal v-if="batchModal.show" width="640px" @close="batchModal.show = false">
      <template #title>批量创建测试订单</template>
      <template v-if="!batchModal.result">
        <div v-if="batchModal.error" class="form-error" style="margin-bottom:12px">{{ batchModal.error }}</div>
        <div class="form-grid">
          <div class="field">
            <label>支付渠道</label>
            <select v-model="batchModal.channel" class="input" @change="onBatchChannelChange">
              <option v-for="c in capabilities" :key="c.channel" :value="c.channel">
                {{ CHANNEL_LABEL[c.channel] || c.channel }}（{{ c.mode }}）
              </option>
            </select>
          </div>
          <div class="field">
            <label>支付场景</label>
            <select v-model="batchModal.scene" class="input">
              <option v-for="s in batchScenes" :key="s.scene" :value="s.scene" :disabled="!s.available">
                {{ SCENE_LABEL[s.scene] || s.scene }}{{ s.available ? '' : '（不可用）' }}
              </option>
            </select>
          </div>
          <div class="field">
            <label>订单数量（1 ~ 20）</label>
            <input v-model.number="batchModal.count" class="input" type="number" min="1" max="20" />
          </div>
          <div class="field">
            <label>每笔金额（元）</label>
            <input v-model="batchModal.amountYuan" class="input" type="number" min="0.01" step="0.01" />
          </div>
          <div class="field span-2">
            <label>商品标题前缀</label>
            <input v-model.trim="batchModal.subjectPrefix" class="input" maxlength="50" placeholder="Rilapay 联调商品" />
          </div>
        </div>
        <div class="hint" style="margin-top:10px">将依次创建 {{ batchModal.count }} 笔订单，标题自动追加 #1、#2…；失败的单笔会单独记录，不影响其他订单。</div>
      </template>
      <template v-else>
        <div class="notice notice-success" style="margin-bottom:12px">
          <div>批量下单完成：成功 <b>{{ batchModal.result.successCount }}</b> 笔，失败 <b>{{ batchModal.result.failedCount }}</b> 笔。</div>
        </div>
        <div class="table-wrap card" style="max-height:320px;overflow-y:auto">
          <table class="table">
            <thead><tr><th>结果</th><th>订单号</th><th>金额</th><th>状态 / 失败原因</th></tr></thead>
            <tbody>
              <tr v-for="(item, idx) in batchModal.result.items" :key="idx">
                <td>
                  <span class="badge" :class="item.success ? 'badge-success' : 'badge-danger'">{{ item.success ? '成功' : '失败' }}</span>
                </td>
                <td class="mono">
                  <button v-if="item.success" class="link-btn mono" @click="openFromBatch(item.order.outTradeNo)">{{ item.order.outTradeNo }}</button>
                  <span v-else>—</span>
                </td>
                <td class="amount">{{ item.success ? yuan(item.order.amount) : '—' }}</td>
                <td>
                  <template v-if="item.success"><Badge kind="status" :value="item.order.status" /></template>
                  <span v-else class="muted">{{ item.message }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
      <template #footer>
        <template v-if="!batchModal.result">
          <button class="btn" @click="batchModal.show = false">取消</button>
          <button class="btn btn-primary" :disabled="batchModal.submitting" @click="submitBatch">
            <span v-if="batchModal.submitting" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
            开始批量下单
          </button>
        </template>
        <template v-else>
          <button class="btn" @click="batchModal.show = false">关闭</button>
          <button class="btn btn-primary" @click="batchModal.show = false; load()">刷新订单列表</button>
        </template>
      </template>
    </Modal>

    <!-- 订单详情 -->
    <OrderDrawer v-if="drawerNo" :out-trade-no="drawerNo" @close="closeOrderDrawer" @updated="load(true)" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { toast } from '../toast'
import { CHANNEL_LABEL, MODE_META, SCENE_LABEL, fmtTime, toCents, yuan } from '../utils'
import Badge from '../components/Badge.vue'
import Modal from '../components/Modal.vue'
import Pagination from '../components/Pagination.vue'
import OrderDrawer from '../components/OrderDrawer.vue'

const route = useRoute()
const router = useRouter()

const statusTabs = [
  { label: '全部', value: '' },
  { label: '待支付 / 支付中', value: 'PENDING' },
  { label: '已支付', value: 'PAID' },
  { label: '退款中', value: 'REFUNDING' },
  { label: '已全额退款', value: 'REFUNDED' },
  { label: '已关闭', value: 'CLOSED' }
]

const filters = reactive({ keyword: '', channel: '', status: '', mode: '', scene: '', dateFrom: '', dateTo: '' })
const pageNo = ref(1)
const pageSize = 15
const total = ref(0)
const list = ref([])
const loading = ref(false)
const error = ref('')
const drawerNo = ref('')
const capabilities = ref([])
let timer = null

const createModal = reactive({
  show: false, loadingCaps: false, submitting: false, error: '',
  channel: 'ALIPAY', scene: 'APP', amountYuan: '0.10', subject: 'Rilapay 沙箱联调商品', expireMinutes: 15, outTradeNo: ''
})
const batchModal = reactive({
  show: false, submitting: false, error: '', result: null,
  channel: 'WECHAT', scene: 'APP', count: 3, amountYuan: '0.10', subjectPrefix: 'Rilapay 联调商品'
})

const currentCap = computed(() => capabilities.value.find(c => c.channel === createModal.channel))
const currentChannelMode = computed(() => currentCap.value?.mode || '')
const currentChannelHint = computed(() => MODE_META[currentChannelMode.value]?.hint || currentCap.value?.reasonMessage || '')
const currentScenes = computed(() => currentCap.value?.scenes || [])
const currentSceneHint = computed(() => {
  const s = currentScenes.value.find(x => x.scene === createModal.scene)
  if (!s) return ''
  return s.available ? `${s.productName} · 单笔限额 ${yuan(s.limits?.minAmount)} ~ ${yuan(s.limits?.maxAmount)}`
    : `${s.reasonCode || ''} ${s.reasonMessage || '当前渠道未开通该场景'}`
})
const batchScenes = computed(() => capabilities.value.find(c => c.channel === batchModal.channel)?.scenes || [])

function params() {
  return { ...filters, pageNo: pageNo.value, pageSize }
}

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    const data = await api('/orders', { params: params() })
    list.value = data.list
    total.value = data.total
    error.value = ''
  } catch (e) {
    if (!silent) error.value = e.message || '加载失败'
  } finally {
    loading.value = false
  }
}

function search() {
  pageNo.value = 1
  load()
}

function setStatus(value) {
  filters.status = value
  search()
}

function reset() {
  Object.assign(filters, { keyword: '', channel: '', status: '', mode: '', scene: '', dateFrom: '', dateTo: '' })
  search()
}

function changePage(p) {
  pageNo.value = p
  load()
}

async function loadCapabilities() {
  try {
    const data = await api('/capabilities')
    capabilities.value = data.channels || []
  } catch (e) {
    capabilities.value = []
  }
}

function openCreate() {
  createModal.error = ''
  createModal.show = true
  if (!capabilities.value.length) {
    createModal.loadingCaps = true
    loadCapabilities().finally(() => (createModal.loadingCaps = false))
  }
}

function onChannelChange() {
  const cap = capabilities.value.find(c => c.channel === createModal.channel)
  const scenes = cap?.scenes || []
  const cur = scenes.find(s => s.scene === createModal.scene)
  if (!cur || !cur.available) {
    const first = scenes.find(s => s.available)
    if (first) createModal.scene = first.scene
  }
}

function onBatchChannelChange() {
  const cap = capabilities.value.find(c => c.channel === batchModal.channel)
  const scenes = cap?.scenes || []
  const cur = scenes.find(s => s.scene === batchModal.scene)
  if (!cur || !cur.available) {
    const first = scenes.find(s => s.available)
    if (first) batchModal.scene = first.scene
  }
}

async function submitCreate() {
  createModal.error = ''
  const cents = toCents(createModal.amountYuan)
  if (!Number.isFinite(cents) || cents <= 0) {
    createModal.error = '请输入大于 0 的金额（元，最多两位小数）'
    return
  }
  if (!createModal.subject) {
    createModal.error = '商品标题必填'
    return
  }
  createModal.submitting = true
  try {
    const data = await api('/orders', {
      method: 'POST',
      body: {
        channel: createModal.channel,
        scene: createModal.scene,
        amount: cents,
        subject: createModal.subject,
        expireMinutes: createModal.expireMinutes || 15,
        outTradeNo: createModal.outTradeNo || ''
      }
    })
    const no = data.order.outTradeNo
    toast(`下单成功：${no}（${yuan(data.order.amount)}）`, 'success', '创建订单')
    createModal.show = false
    createModal.outTradeNo = ''
    pageNo.value = 1
    await load()
    openOrder(no)
  } catch (e) {
    createModal.error = e.message || '下单失败'
  } finally {
    createModal.submitting = false
  }
}

function openBatch() {
  batchModal.error = ''
  batchModal.result = null
  batchModal.show = true
  if (!capabilities.value.length) loadCapabilities().then(onBatchChannelChange)
}

async function submitBatch() {
  batchModal.error = ''
  const cents = toCents(batchModal.amountYuan)
  if (!Number.isFinite(cents) || cents <= 0) {
    batchModal.error = '请输入大于 0 的金额'
    return
  }
  const count = Number(batchModal.count)
  if (!Number.isInteger(count) || count < 1 || count > 20) {
    batchModal.error = '订单数量必须为 1 ~ 20 的整数'
    return
  }
  batchModal.submitting = true
  try {
    const data = await api('/orders/batch', {
      method: 'POST',
      body: {
        channel: batchModal.channel,
        scene: batchModal.scene,
        count,
        amount: cents,
        subjectPrefix: batchModal.subjectPrefix || 'Rilapay 联调商品',
        expireMinutes: 15
      }
    })
    batchModal.result = data
    toast(`批量下单完成：成功 ${data.successCount} 笔，失败 ${data.failedCount} 笔`, data.failedCount ? 'warn' : 'success')
    load(true)
  } catch (e) {
    batchModal.error = e.message || '批量下单失败'
  } finally {
    batchModal.submitting = false
  }
}

function openFromBatch(no) {
  batchModal.show = false
  load()
  openOrder(no)
}

function openOrder(no) {
  drawerNo.value = no
  if (route.query.order !== no) {
    router.replace({ path: '/orders', query: { ...route.query, order: no } })
  }
}

function closeOrderDrawer() {
  drawerNo.value = ''
  const q = { ...route.query }
  delete q.order
  router.replace({ path: '/orders', query: q })
  load(true)
}

watch(() => route.query.order, (val) => {
  if (val && val !== drawerNo.value) {
    drawerNo.value = String(val)
  } else if (!val && drawerNo.value) {
    drawerNo.value = ''
  }
})

onMounted(async () => {
  if (route.query.order) drawerNo.value = String(route.query.order)
  if (typeof route.query.channel === 'string') filters.channel = route.query.channel
  if (typeof route.query.status === 'string') filters.status = route.query.status
  if (typeof route.query.mode === 'string') filters.mode = route.query.mode
  if (typeof route.query.keyword === 'string') filters.keyword = route.query.keyword
  await Promise.all([load(), loadCapabilities()])
  timer = setInterval(() => {
    if (document.visibilityState === 'visible' && !createModal.show && !batchModal.show) load(true)
  }, 12000)
})
onUnmounted(() => clearInterval(timer))
</script>
