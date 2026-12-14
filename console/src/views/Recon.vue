<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">对账中心</h1>
        <div class="page-desc">下载渠道账单 → 与本地已支付订单逐笔比对 → 输出差异明细与账单文件，验证账实一致。</div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="loadTasks()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新任务
        </button>
      </div>
    </div>

    <!-- 发起对账 -->
    <div class="card" style="margin-bottom:16px">
      <div class="card-head">
        <div>
          <div class="card-title">发起对账任务</div>
          <div class="card-sub">同一账单日 + 渠道 + 账单类型已有任务时默认复用，勾选「强制重跑」会重新下载账单并重算差异</div>
        </div>
      </div>
      <div class="card-body">
        <div class="filters">
          <div class="field">
            <label>账单日期</label>
            <input v-model="form.billDate" class="input" type="date" :max="today" />
          </div>
          <div class="field">
            <label>渠道</label>
            <select v-model="form.channel" class="input">
              <option v-for="c in capabilities" :key="c.channel" :value="c.channel">
                {{ CHANNEL_LABEL[c.channel] || c.channel }}（{{ c.mode }}）
              </option>
            </select>
          </div>
          <div class="field">
            <label>账单类型</label>
            <select v-model="form.billType" class="input">
              <option value="TRADE">交易账单 TRADE</option>
              <option value="REFUND">退款账单 REFUND</option>
            </select>
          </div>
          <label class="flex gap-8" style="padding-bottom:9px;cursor:pointer;font-size:13px">
            <input v-model="form.force" type="checkbox" /> 强制重跑
          </label>
          <button class="btn btn-primary" :disabled="creating" @click="createRecon">
            <span v-if="creating" class="spinner" style="width:12px;height:12px;border-top-color:#fff"></span>
            发起对账
          </button>
        </div>
        <div class="hint" style="margin-top:10px">{{ billDateHint }}</div>
        <div v-if="formError" class="form-error" style="margin-top:10px">{{ formError }}</div>
      </div>
    </div>

    <!-- 任务列表 -->
    <div class="card" style="margin-bottom:16px;overflow:hidden">
      <div class="card-head">
        <div>
          <div class="card-title">对账任务</div>
          <div class="card-sub">共 {{ tasks.length }} 条 · 点击任务查看差异明细与账单</div>
        </div>
        <button class="btn btn-sm btn-ghost" @click="loadTasks()">刷新</button>
      </div>
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>任务 ID</th>
              <th>账单日</th>
              <th>渠道 / 模式</th>
              <th>类型</th>
              <th>状态</th>
              <th>渠道笔数</th>
              <th>本地笔数</th>
              <th>匹配</th>
              <th>差异</th>
              <th>渠道金额</th>
              <th>本地金额</th>
              <th>创建 / 完成</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !tasks.length"><td colspan="13"><div class="loading-line"><span class="spinner"></span>加载对账任务…</div></td></tr>
            <tr v-else-if="!tasks.length"><td colspan="13"><div class="empty-state"><div class="big">∅</div>暂无对账任务，选择账单日与渠道后点击「发起对账」。</div></td></tr>
            <tr v-for="t in tasks" :key="t.taskId" class="clickable" :class="{ 'row-active': selectedTaskId === t.taskId }"
                @click="selectTask(t.taskId)">
              <td class="mono" style="font-size:11.5px">{{ t.taskId }}</td>
              <td class="nowrap">{{ t.billDate }}</td>
              <td class="nowrap">
                {{ CHANNEL_LABEL[t.channel] || t.channel }}
                <div style="margin-top:2px"><Badge kind="mode" :value="modeOf(t.channel)" /></div>
              </td>
              <td><span class="badge badge-outline">{{ t.billType }}</span></td>
              <td>
                <Badge kind="status" :value="t.status" />
                <div v-if="t.errorCode" class="muted" style="font-size:11px">错误码 {{ t.errorCode }}</div>
                <div v-if="t.reused" class="muted" style="font-size:11px">复用已有任务</div>
              </td>
              <td>{{ t.channelCount }}</td>
              <td>{{ t.localCount }}</td>
              <td>{{ t.matchedCount }}</td>
              <td>
                <span class="badge" :class="t.diffCount > 0 ? 'badge-danger' : 'badge-success'">{{ t.diffCount }}</span>
              </td>
              <td class="amount">{{ yuan(t.channelAmount) }}</td>
              <td class="amount">{{ yuan(t.localAmount) }}</td>
              <td class="nowrap" style="font-size:11.5px">
                <div>创建 {{ fmtShortTime(t.createdAt) }}</div>
                <div class="muted">完成 {{ t.finishedAt ? fmtShortTime(t.finishedAt) : '—' }}</div>
              </td>
              <td class="nowrap">
                <button class="btn btn-sm" @click.stop="selectTask(t.taskId)">查看</button>
                <button class="btn btn-sm" style="margin-left:4px" @click.stop="downloadStatement(t)">账单</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- 任务详情 -->
    <template v-if="selectedTaskId">
      <div v-if="detailLoading && !detail" class="card"><div class="loading-line"><span class="spinner"></span>加载任务详情…</div></div>
      <template v-else-if="detail">
        <div class="card" style="margin-bottom:16px">
          <div class="card-head">
            <div>
              <div class="card-title flex gap-8">
                任务详情
                <span class="mono muted" style="font-size:12px">{{ detail.task.taskId }}</span>
                <Badge kind="status" :value="detail.task.status" />
              </div>
              <div class="card-sub">账单日 {{ detail.task.billDate }} · {{ CHANNEL_LABEL[detail.task.channel] }} · {{ detail.task.billType }}</div>
            </div>
            <div class="flex gap-8">
              <button class="btn btn-sm" @click="selectTask(selectedTaskId, true)">刷新详情</button>
              <button class="btn btn-sm btn-primary" @click="downloadStatement(detail.task)">下载账单 CSV</button>
            </div>
          </div>
          <div class="card-body">
            <div class="stat-strip" style="margin-bottom:14px">
              <div class="strip-item"><div class="k">渠道账单笔数 / 金额</div><div class="v">{{ detail.task.channelCount }} 笔 · {{ yuan(detail.task.channelAmount) }}</div></div>
              <div class="strip-item"><div class="k">本地订单笔数 / 金额</div><div class="v">{{ detail.task.localCount }} 笔 · {{ yuan(detail.task.localAmount) }}</div></div>
              <div class="strip-item"><div class="k">匹配笔数</div><div class="v" style="color:var(--success)">{{ detail.task.matchedCount }}</div></div>
              <div class="strip-item"><div class="k">差异笔数</div><div class="v" :style="{ color: detail.task.diffCount > 0 ? 'var(--danger)' : 'var(--success)' }">{{ detail.task.diffCount }}</div></div>
            </div>
            <div class="kv-grid">
              <div class="kv-item"><div class="k">创建时间</div><div class="v">{{ fmtTime(detail.task.createdAt) }}</div></div>
              <div class="kv-item"><div class="k">开始 / 完成时间</div><div class="v">{{ fmtTime(detail.task.startedAt) }} → {{ fmtTime(detail.task.finishedAt) }}</div></div>
              <div class="kv-item" v-if="detail.task.errorCode"><div class="k">错误码</div><div class="v" style="color:var(--danger)">{{ detail.task.errorCode }}</div></div>
              <div class="kv-item" v-if="statementMeta">
                <div class="k">账单文件</div>
                <div class="v">
                  {{ statementMeta.recordCount }} 条记录 · 交易 {{ yuan(statementMeta.totalAmount) }} · 退款 {{ yuan(statementMeta.refundAmount) }}
                  <div class="muted mono" style="font-size:11px">checksum {{ statementMeta.checksum }}</div>
                </div>
              </div>
              <div class="kv-item" v-else>
                <div class="k">账单文件</div>
                <div class="v muted">尚未生成（对账成功完成后可下载）</div>
              </div>
            </div>
          </div>
        </div>

        <div class="card" style="overflow:hidden">
          <div class="card-head">
            <div>
              <div class="card-title">差异明细</div>
              <div class="card-sub">按差异类型逐笔展示本地与渠道的金额/状态差异</div>
            </div>
            <span class="badge" :class="detail.diffs.length ? 'badge-danger' : 'badge-success'">{{ detail.diffs.length }} 条差异</span>
          </div>
          <div class="table-wrap">
            <table class="table">
              <thead>
                <tr>
                  <th>差异类型</th>
                  <th>订单号</th>
                  <th>渠道交易号</th>
                  <th>本地金额</th>
                  <th>渠道金额</th>
                  <th>本地状态</th>
                  <th>渠道状态</th>
                  <th>处理状态</th>
                  <th>备注</th>
                  <th>创建时间</th>
                </tr>
              </thead>
              <tbody>
                <tr v-if="!detail.diffs.length">
                  <td colspan="10"><div class="empty-state" style="padding:24px">无差异，本地与渠道账单完全一致。</div></td>
                </tr>
                <tr v-for="d in detail.diffs" :key="d.diffId">
                  <td><span class="badge" :class="diffTone(d.diffType)">{{ DIFF_TYPE_LABEL[d.diffType] || d.diffType }}</span></td>
                  <td>
                    <button class="link-btn mono" @click="$router.push({ path: '/orders', query: { order: d.outTradeNo } })">{{ d.outTradeNo }}</button>
                  </td>
                  <td class="mono" style="font-size:12px">{{ d.channelTradeNo || '—' }}</td>
                  <td class="amount">{{ yuan(d.localAmount) }}</td>
                  <td class="amount" :style="{ color: d.localAmount !== d.channelAmount ? 'var(--danger)' : 'inherit' }">{{ yuan(d.channelAmount) }}</td>
                  <td><Badge kind="status" :value="d.localStatus" /></td>
                  <td style="font-size:12px">{{ d.channelStatus || '—' }}</td>
                  <td><span class="badge badge-muted">{{ d.handleStatus }}</span></td>
                  <td style="font-size:12px">{{ d.handleRemark || '—' }}</td>
                  <td class="nowrap" style="font-size:11.5px">{{ fmtShortTime(d.createdAt) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { api, apiBlob, downloadBlob } from '../api'
import { toast } from '../toast'
import { CHANNEL_LABEL, DIFF_TYPE_LABEL, fmtShortTime, fmtTime, todayStr, yuan } from '../utils'
import Badge from '../components/Badge.vue'

const today = todayStr()
const capabilities = ref([])
const tasks = ref([])
const loading = ref(false)
const creating = ref(false)
const formError = ref('')
const selectedTaskId = ref('')
const detail = ref(null)
const detailLoading = ref(false)
const statementMeta = ref(null)
const form = reactive({ billDate: today, channel: 'ALIPAY', billType: 'TRADE', force: false })
let timer = null

const modeMap = computed(() => {
  const m = {}
  capabilities.value.forEach(c => (m[c.channel] = c.mode))
  return m
})

function modeOf(channel) {
  return modeMap.value[channel] || 'UNKNOWN'
}

const billDateHint = computed(() => {
  const mode = modeOf(form.channel)
  if (mode === 'REAL') {
    return `当前 ${CHANNEL_LABEL[form.channel] || form.channel} 为 REAL 真实渠道：只能对 T-1（${todayStr(-1)} 及更早）的账单发起对账。`
  }
  return `当前 ${CHANNEL_LABEL[form.channel] || form.channel} 为 ${mode} 渠道：没有真实日终出账时间，允许对当天（${today}）发起对账，便于联调验证。`
})

async function loadCapabilities() {
  try {
    const data = await api('/capabilities')
    capabilities.value = data.channels || []
  } catch (e) {
    capabilities.value = []
  }
}

async function loadTasks(silent = false) {
  if (!silent) loading.value = true
  try {
    const data = await api('/recons')
    tasks.value = data.tasks || []
  } catch (e) {
    if (!silent) toast(e.message || '加载对账任务失败', 'error')
  } finally {
    loading.value = false
  }
}

async function createRecon() {
  formError.value = ''
  if (!form.billDate) {
    formError.value = '请选择账单日期'
    return
  }
  creating.value = true
  try {
    const task = await api('/recons', {
      method: 'POST',
      body: { billDate: form.billDate, channel: form.channel, billType: form.billType, force: form.force }
    })
    toast(`对账任务已创建：${task.taskId}${task.reused ? '（复用已有任务）' : ''}`, 'success', '发起对账')
    await loadTasks()
    await selectTask(task.taskId)
  } catch (e) {
    formError.value = e.message || '发起对账失败'
  } finally {
    creating.value = false
  }
}

async function selectTask(taskId, force = false) {
  if (!force && selectedTaskId.value === taskId && detail.value) return
  selectedTaskId.value = taskId
  detailLoading.value = true
  statementMeta.value = null
  try {
    const data = await api(`/recons/${encodeURIComponent(taskId)}`)
    detail.value = data
    if (data.task.status === 'SUCCESS') {
      loadStatementMeta(data.task)
    }
  } catch (e) {
    toast(e.message || '加载任务详情失败', 'error')
  } finally {
    detailLoading.value = false
  }
}

async function loadStatementMeta(task) {
  if (!task) return
  try {
    statementMeta.value = await api('/statements', {
      params: { billDate: task.billDate, channel: task.channel, billType: task.billType || 'TRADE' }
    })
  } catch (e) {
    statementMeta.value = null
  }
}

async function downloadStatement(task) {
  if (!task) return
  try {
    const blob = await apiBlob(`/statements/${encodeURIComponent(task.billDate)}/download`, {
      params: { channel: task.channel, billType: task.billType || 'TRADE' }
    })
    downloadBlob(blob, `${String(task.channel).toLowerCase()}-${task.billDate}-${String(task.billType || 'TRADE').toLowerCase()}.csv`)
    toast('账单 CSV 已下载', 'success')
  } catch (e) {
    toast(e.message || '账单尚未生成', 'error', '下载账单失败')
  }
}

function diffTone(type) {
  if (type === 'AMOUNT_MISMATCH') return 'badge-danger'
  if (type === 'STATUS_MISMATCH') return 'badge-warn'
  if (type === 'REFUND_MISMATCH') return 'badge-purple'
  return 'badge-info'
}

onMounted(async () => {
  await Promise.all([loadCapabilities(), loadTasks()])
  timer = setInterval(async () => {
    if (document.visibilityState !== 'visible') return
    const running = tasks.value.some(t => t.status === 'RUNNING')
    if (running) {
      await loadTasks(true)
      if (selectedTaskId.value) {
        try {
          const data = await api(`/recons/${encodeURIComponent(selectedTaskId.value)}`)
          detail.value = data
          if (data.task.status === 'SUCCESS' && !statementMeta.value) loadStatementMeta(data.task)
        } catch (e) {
          /* ignore polling errors */
        }
      }
    }
  }, 2000)
})
onUnmounted(() => clearInterval(timer))
</script>

<style scoped>
.row-active { background: #eff6ff; }
</style>
