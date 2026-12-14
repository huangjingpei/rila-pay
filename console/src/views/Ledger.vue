<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">资金明细</h1>
        <div class="page-desc">按「收款 / 退款」逐笔汇总资金流水，区分渠道模式（真实 / 沙箱 / 模拟），支持导出 CSV。</div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="load()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新
        </button>
        <button class="btn btn-primary" :disabled="exporting" @click="exportCsv">{{ exporting ? '导出中…' : '导出 CSV' }}</button>
      </div>
    </div>

    <div v-if="error" class="notice notice-danger" style="margin-bottom:16px">{{ error }}</div>

    <!-- 汇总指标 -->
    <div class="grid grid-4" style="margin-bottom:16px">
      <div class="card stat">
        <div class="stat-label">累计实收</div>
        <div class="stat-value" style="color:var(--success)">{{ yuan(funds.paidAmount) }}</div>
        <div class="stat-sub">已支付 {{ funds.paidOrderCount }} 笔</div>
        <div class="stat-accent accent-green">收</div>
      </div>
      <div class="card stat">
        <div class="stat-label">累计已退（成功）</div>
        <div class="stat-value" style="color:var(--warn)">{{ yuan(funds.refundedAmount) }}</div>
        <div class="stat-sub">成功 {{ funds.refundSuccessCount }} 笔 · 失败 {{ funds.refundFailCount }} 笔</div>
        <div class="stat-accent accent-orange">退</div>
      </div>
      <div class="card stat">
        <div class="stat-label">净入账</div>
        <div class="stat-value">{{ yuan(funds.netAmount) }}</div>
        <div class="stat-sub">实收 − 已成功退款</div>
        <div class="stat-accent accent-blue">净</div>
      </div>
      <div class="card stat">
        <div class="stat-label">退款中（在处理）</div>
        <div class="stat-value" style="color:var(--info)">{{ yuan(funds.refundingAmount) }}</div>
        <div class="stat-sub">当前筛选结果：收 {{ yuan(data?.filteredInAmount || 0) }} / 退 {{ yuan(data?.filteredOutAmount || 0) }}</div>
        <div class="stat-accent accent-purple">流</div>
      </div>
    </div>

    <!-- 模式与渠道分布 -->
    <div class="grid grid-2" style="margin-bottom:16px">
      <div class="card">
        <div class="card-head">
          <div>
            <div class="card-title">按渠道模式汇总</div>
            <div class="card-sub">明确区分真实资金与虚拟/模拟资金</div>
          </div>
        </div>
        <div class="card-body">
          <div v-for="m in funds.byMode || []" :key="m.mode" class="flex gap-12 wrap"
               style="padding:9px 0;border-bottom:1px solid var(--line-2);align-items:center">
            <Badge kind="mode" :value="m.mode" />
            <span class="muted" style="font-size:12px;min-width:150px">{{ MODE_META[m.mode]?.hint || '' }}</span>
            <div class="grow"></div>
            <span style="font-size:12.5px">实收 <b>{{ yuan(m.paidAmount) }}</b></span>
            <span style="font-size:12.5px">已退 <b>{{ yuan(m.refundedAmount) }}</b></span>
            <span style="font-size:12.5px">净额 <b>{{ yuan(m.netAmount) }}</b></span>
            <span class="muted" style="font-size:12px">{{ m.orderCount }} 单</span>
          </div>
          <div v-if="!(funds.byMode || []).length" class="empty-state">暂无数据</div>
        </div>
      </div>
      <div class="card">
        <div class="card-head">
          <div>
            <div class="card-title">近 7 日资金趋势</div>
            <div class="card-sub">实收 vs 退款（元）</div>
          </div>
          <div class="chart-legend" style="margin:0">
            <span><i style="background:#2563eb"></i>收款</span>
            <span><i style="background:#f59e0b"></i>退款</span>
          </div>
        </div>
        <div class="card-body" style="padding-top:8px">
          <svg class="chart" viewBox="0 0 720 190" preserveAspectRatio="xMidYMid meet">
            <line x1="20" y1="165" x2="700" y2="165" stroke="#e2e8f0" stroke-width="1" />
            <g v-for="(p, i) in funds.dailyTrend || []" :key="p.date">
              <rect :x="barX(i) - 15" :y="165 - barH(p.paidAmount)" :width="14" :height="barH(p.paidAmount)" rx="3" fill="#2563eb">
                <title>{{ p.date }} 收款 {{ yuan(p.paidAmount) }}</title>
              </rect>
              <rect :x="barX(i) + 1" :y="165 - barH(p.refundAmount)" :width="14" :height="barH(p.refundAmount)" rx="3" fill="#f59e0b">
                <title>{{ p.date }} 退款 {{ yuan(p.refundAmount) }}</title>
              </rect>
              <text :x="barX(i)" y="183" text-anchor="middle" font-size="11" fill="#64748b">{{ p.label }}</text>
            </g>
          </svg>
        </div>
      </div>
    </div>

    <!-- 筛选 -->
    <div class="card card-pad" style="margin-bottom:16px">
      <div class="filters">
        <div class="field grow">
          <label>关键词</label>
          <input v-model.trim="filters.keyword" class="input" placeholder="订单号 / 退款单号 / 商品 / 渠道交易号" @keyup.enter="search" />
        </div>
        <div class="field">
          <label>流水类型</label>
          <select v-model="filters.type" class="input" @change="search">
            <option value="">全部</option>
            <option value="PAYMENT">收款</option>
            <option value="REFUND">退款</option>
          </select>
        </div>
        <div class="field">
          <label>渠道</label>
          <select v-model="filters.channel" class="input" @change="search">
            <option value="">全部</option>
            <option value="ALIPAY">支付宝</option>
            <option value="WECHAT">微信支付</option>
          </select>
        </div>
        <div class="field">
          <label>渠道模式</label>
          <select v-model="filters.mode" class="input" @change="search">
            <option value="">全部</option>
            <option value="REAL">真实 REAL</option>
            <option value="SANDBOX">沙箱 SANDBOX</option>
            <option value="MOCK">模拟 MOCK</option>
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
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>发生时间</th>
              <th>类型</th>
              <th>金额</th>
              <th>状态</th>
              <th>渠道</th>
              <th>模式</th>
              <th>订单号</th>
              <th>退款单号</th>
              <th>商品 / 原因</th>
              <th>渠道交易号</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !list.length">
              <td colspan="10"><div class="loading-line"><span class="spinner"></span>加载资金流水…</div></td>
            </tr>
            <tr v-else-if="!list.length">
              <td colspan="10"><div class="empty-state"><div class="big">∅</div>暂无资金流水（只有支付成功与退款记录会进入资金明细）</div></td>
            </tr>
            <tr v-for="row in list" :key="row.id">
              <td class="nowrap" style="font-size:12px">{{ fmtTime(row.occurredAt) }}</td>
              <td>
                <span class="badge" :class="row.direction === 'IN' ? 'badge-success' : 'badge-warn'">
                  {{ row.direction === 'IN' ? '收款' : '退款' }}
                </span>
              </td>
              <td class="amount" :style="{ color: row.direction === 'IN' ? 'var(--success)' : 'var(--warn)' }">
                {{ row.direction === 'IN' ? '+' : '−' }}{{ yuan(row.amount) }}
              </td>
              <td><Badge kind="status" :value="row.status" /></td>
              <td class="nowrap">{{ CHANNEL_LABEL[row.channel] || row.channel }}</td>
              <td><Badge kind="mode" :value="row.channelMode || 'UNKNOWN'" /></td>
              <td>
                <button class="link-btn mono" @click="$router.push({ path: '/orders', query: { order: row.outTradeNo } })">{{ row.outTradeNo }}</button>
              </td>
              <td class="mono" style="font-size:12px">{{ row.outRefundNo || '—' }}</td>
              <td style="max-width:180px">{{ row.subject || '—' }}</td>
              <td class="mono" style="font-size:11.5px">{{ row.channelTradeNo || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <Pagination :page-no="pageNo" :page-size="pageSize" :total="total" @change="changePage" />
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, apiBlob, downloadBlob } from '../api'
import { toast } from '../toast'
import { CHANNEL_LABEL, MODE_META, fmtTime, todayStr, yuan } from '../utils'
import Badge from '../components/Badge.vue'
import Pagination from '../components/Pagination.vue'

const filters = reactive({ keyword: '', type: '', channel: '', mode: '', dateFrom: '', dateTo: '' })
const pageNo = ref(1)
const pageSize = 20
const total = ref(0)
const list = ref([])
const data = ref(null)
const loading = ref(false)
const error = ref('')
const exporting = ref(false)

const funds = computed(() => data.value?.funds || {})
const maxTrend = computed(() => {
  const vals = (funds.value.dailyTrend || []).flatMap(p => [p.paidAmount || 0, p.refundAmount || 0])
  return Math.max(1, ...vals)
})

function barH(cents) {
  const v = Number(cents || 0)
  if (v <= 0) return 0
  return Math.max(3, (v / maxTrend.value) * 130)
}
function barX(i) {
  return (720 / 7) * i + 720 / 7 / 2
}

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    const res = await api('/ledger', { params: { ...filters, pageNo: pageNo.value, pageSize } })
    data.value = res
    list.value = res.list
    total.value = res.total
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
function reset() {
  Object.assign(filters, { keyword: '', type: '', channel: '', mode: '', dateFrom: '', dateTo: '' })
  search()
}
function changePage(p) {
  pageNo.value = p
  load()
}

async function exportCsv() {
  exporting.value = true
  try {
    const blob = await apiBlob('/ledger/export', { params: { ...filters } })
    downloadBlob(blob, `rilapay-ledger-${todayStr()}.csv`)
    toast('资金明细 CSV 已导出', 'success')
  } catch (e) {
    toast(e.message || '导出失败', 'error')
  } finally {
    exporting.value = false
  }
}

onMounted(() => load())
</script>
