<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">退款管理</h1>
        <div class="page-desc">查看全部退款单状态，向渠道刷新退款结果或对失败/处理中的退款单发起重试。发起新退款请进入对应订单详情。</div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="load()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新
        </button>
        <button class="btn btn-primary" @click="$router.push('/orders')">去订单列表</button>
      </div>
    </div>

    <div class="card card-pad" style="margin-bottom:16px">
      <div class="filters">
        <div class="field grow">
          <label>关键词</label>
          <input v-model.trim="filters.keyword" class="input" placeholder="退款单号 / 订单号 / 渠道退款号" @keyup.enter="search" />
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
          <label>退款状态</label>
          <select v-model="filters.status" class="input" @change="search">
            <option value="">全部状态</option>
            <option value="APPLIED">已申请</option>
            <option value="PROCESSING">处理中</option>
            <option value="SUCCESS">成功</option>
            <option value="FAIL">失败</option>
            <option value="CLOSED">已关闭</option>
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
              <th>退款单号</th>
              <th>原订单号</th>
              <th>渠道 / 模式</th>
              <th>退款金额</th>
              <th>订单实收 / 已退</th>
              <th>状态</th>
              <th>原因</th>
              <th>渠道退款号</th>
              <th>创建 / 退款时间</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !list.length">
              <td colspan="10"><div class="loading-line"><span class="spinner"></span>加载退款单…</div></td>
            </tr>
            <tr v-else-if="!list.length">
              <td colspan="10"><div class="empty-state"><div class="big">∅</div>暂无退款记录。订单支付成功后，在订单详情里可以发起全额或部分退款。</div></td>
            </tr>
            <tr v-for="r in list" :key="r.outRefundNo">
              <td class="mono nowrap">{{ r.outRefundNo }}</td>
              <td>
                <button class="link-btn mono" @click="$router.push({ path: '/orders', query: { order: r.outTradeNo } })">{{ r.outTradeNo }}</button>
                <div v-if="r.orderSubject" class="muted" style="font-size:11.5px">{{ r.orderSubject }}</div>
              </td>
              <td class="nowrap">
                {{ CHANNEL_LABEL[r.channel] || r.channel }}
                <div style="margin-top:2px"><Badge kind="mode" :value="r.channelMode || 'UNKNOWN'" /></div>
              </td>
              <td class="amount">{{ yuan(r.refundAmount) }}</td>
              <td style="font-size:12px" class="nowrap">
                <div>实收 {{ yuan(r.orderPaidAmount) }}</div>
                <div class="muted">已退 {{ yuan(r.orderRefundedAmount) }} · 订单 <Badge kind="status" :value="r.orderStatus" /></div>
              </td>
              <td>
                <Badge kind="status" :value="r.status" />
                <div v-if="r.failCode" class="muted" style="font-size:11px">失败码 {{ r.failCode }}</div>
                <div v-if="r.attemptCount > 1" class="muted" style="font-size:11px">尝试 {{ r.attemptCount }} 次</div>
              </td>
              <td style="max-width:150px">{{ r.reason || '—' }}</td>
              <td class="mono" style="font-size:12px">{{ r.channelRefundNo || '—' }}</td>
              <td class="nowrap" style="font-size:12px">
                <div>{{ fmtTime(r.createdAt) }}</div>
                <div class="muted">退款 {{ fmtTime(r.refundedAt) }}</div>
              </td>
              <td class="nowrap">
                <button class="btn btn-sm" :disabled="!!busy" @click="queryRefund(r)">刷新</button>
                <button v-if="r.status === 'FAIL' || r.status === 'APPLIED'" class="btn btn-sm" style="margin-left:4px"
                        :disabled="!!busy" @click="retryRefund(r)">重试</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <Pagination :page-no="pageNo" :page-size="pageSize" :total="total" @change="changePage" />
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../api'
import { toast } from '../toast'
import { CHANNEL_LABEL, STATUS_LABEL, fmtTime, yuan } from '../utils'
import Badge from '../components/Badge.vue'
import Pagination from '../components/Pagination.vue'

const filters = reactive({ keyword: '', channel: '', status: '', dateFrom: '', dateTo: '' })
const pageNo = ref(1)
const pageSize = 15
const total = ref(0)
const list = ref([])
const loading = ref(false)
const error = ref('')
const busy = ref(false)

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    const data = await api('/refunds', { params: { ...filters, pageNo: pageNo.value, pageSize } })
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
function reset() {
  Object.assign(filters, { keyword: '', channel: '', status: '', dateFrom: '', dateTo: '' })
  search()
}
function changePage(p) {
  pageNo.value = p
  load()
}

async function queryRefund(r) {
  busy.value = true
  try {
    const data = await api(`/refunds/${encodeURIComponent(r.outRefundNo)}/query`, { method: 'POST', params: { refresh: true } })
    toast(`退款单 ${r.outRefundNo} 当前状态：${STATUS_LABEL[data.refund.status] || data.refund.status}`, 'info', '刷新退款')
    await load(true)
  } catch (e) {
    toast(e.message, 'error', '刷新退款失败')
  } finally {
    busy.value = false
  }
}

async function retryRefund(r) {
  if (!window.confirm(`确认重试退款单 ${r.outRefundNo}（${yuan(r.refundAmount)}）？`)) return
  busy.value = true
  try {
    const data = await api(`/refunds/${encodeURIComponent(r.outRefundNo)}/retry`, { method: 'POST' })
    toast(`重试完成，状态：${STATUS_LABEL[data.refund.status] || data.refund.status}（第 ${data.attemptCount} 次尝试）`,
      data.refund.status === 'SUCCESS' ? 'success' : 'info', '重试退款')
    await load(true)
  } catch (e) {
    toast(e.message, 'error', '重试退款失败')
  } finally {
    busy.value = false
  }
}

onMounted(() => load())
</script>
