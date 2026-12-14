<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">系统与渠道</h1>
        <div class="page-desc">渠道运行态、缺失配置清单、各场景能力矩阵与进程内指标快照。</div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="load()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新
        </button>
      </div>
    </div>

    <div v-if="!data" class="card"><div class="loading-line"><span class="spinner"></span>加载系统状态…</div></div>

    <template v-else>
      <div class="grid grid-2" style="margin-bottom:16px">
        <div v-for="c in channels" :key="c.channel" class="card">
          <div class="card-head">
            <div class="flex gap-8 wrap">
              <div class="card-title">{{ CHANNEL_LABEL[c.channel] || c.channel }}</div>
              <Badge kind="mode" :value="c.mode" />
              <span class="badge" :class="c.available ? 'badge-success' : 'badge-danger'">{{ c.available ? '可用' : '不可用' }}</span>
              <span v-if="c.realReady" class="badge badge-outline">真实适配器已装载</span>
            </div>
          </div>
          <div class="card-body">
            <div class="notice" :class="modeNoticeClass(c.mode)" style="margin-bottom:12px">
              <div>{{ c.message || c.reasonMessage || MODE_META[c.mode]?.hint }}</div>
            </div>
            <div class="field-label" style="margin-bottom:5px">缺失配置项</div>
            <div v-if="c.missingConfig && c.missingConfig.length" class="flex gap-6 wrap" style="margin-bottom:12px">
              <span v-for="m in c.missingConfig" :key="m" class="badge badge-danger mono" style="font-size:11px">{{ m }}</span>
            </div>
            <div v-else class="muted" style="font-size:12.5px;margin-bottom:12px">无缺失，渠道参数齐全</div>

            <div class="field-label" style="margin-bottom:6px">场景能力</div>
            <div class="table-wrap" style="border:1px solid var(--line-2);border-radius:10px">
              <table class="table">
                <thead>
                  <tr><th>场景</th><th>产品</th><th>状态</th><th>限额（元）</th><th>必填字段</th><th>部分退款</th></tr>
                </thead>
                <tbody>
                  <tr v-for="s in scenesOf(c.channel)" :key="s.scene">
                    <td class="nowrap">{{ SCENE_LABEL[s.scene] || s.scene }}</td>
                    <td>{{ s.productName }}</td>
                    <td>
                      <span class="badge" :class="s.available ? 'badge-success' : 'badge-muted'">{{ s.available ? '可用' : '未开通' }}</span>
                      <div v-if="!s.available && s.reasonMessage" class="muted" style="font-size:11px">{{ s.reasonMessage }}</div>
                    </td>
                    <td class="nowrap" style="font-size:12px">{{ yuan(s.limits?.minAmount) }} ~ {{ yuan(s.limits?.maxAmount) }}</td>
                    <td style="font-size:12px">{{ (s.requiredFields || []).join(', ') || '—' }}</td>
                    <td>{{ s.supportsPartialRefund ? '支持' : '不支持' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>
      </div>

      <div class="grid grid-2-1" style="margin-bottom:16px">
        <div class="card">
          <div class="card-head">
            <div>
              <div class="card-title">指标快照</div>
              <div class="card-sub">进程内计数器（重启归零，用于排查与演示）</div>
            </div>
          </div>
          <div class="card-body">
            <div v-if="!counterEntries.length" class="empty-state">暂无指标计数</div>
            <div v-else class="grid grid-3" style="gap:10px">
              <div v-for="[k, v] in counterEntries" :key="k" class="strip-item">
                <div class="k mono" style="font-size:11px">{{ k }}</div>
                <div class="v">{{ v }}</div>
              </div>
            </div>
          </div>
        </div>

        <div class="card">
          <div class="card-head">
            <div class="card-title">接入信息</div>
          </div>
          <div class="card-body">
            <div class="kv-grid" style="grid-template-columns:minmax(0,1fr)">
              <div class="kv-item">
                <div class="k">公网基础地址</div>
                <div class="v mono">{{ data.publicBaseUrl || '（未配置）' }}</div>
              </div>
              <div class="kv-item">
                <div class="k">渠道模式汇总</div>
                <div class="v mono">{{ data.channelSummary }}</div>
              </div>
              <div class="kv-item">
                <div class="k">支付宝回调地址</div>
                <div class="v mono break-all">{{ base }}/v1/notify/alipay</div>
              </div>
              <div class="kv-item">
                <div class="k">微信支付回调地址</div>
                <div class="v mono break-all">{{ base }}/v1/notify/wechat</div>
              </div>
              <div class="kv-item">
                <div class="k">存活探针</div>
                <div class="v mono break-all">{{ base }}/healthz</div>
              </div>
              <div class="kv-item">
                <div class="k">控制台地址</div>
                <div class="v mono break-all">{{ base }}/console/</div>
              </div>
            </div>
            <div class="hint" style="margin-top:12px">
              控制台接口位于 <span class="code-inline">/api/console/**</span>，使用独立的
              <span class="code-inline">X-Console-Token</span> 鉴权，不走商户 API 的签名与时间戳体系；
              令牌保存在服务端 <span class="code-inline">CONSOLE_ADMIN_TOKEN</span> 环境变量。
            </div>
          </div>
        </div>
      </div>

      <div class="card card-pad flex gap-12 wrap" style="align-items:center">
        <div class="grow">
          <div style="font-weight:600">当前登录会话</div>
          <div class="muted" style="font-size:12.5px">令牌只保存在本机浏览器 localStorage，退出后需重新输入令牌。</div>
        </div>
        <button class="btn btn-danger" @click="logout">退出登录</button>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, setToken } from '../api'
import { CHANNEL_LABEL, MODE_META, SCENE_LABEL, yuan } from '../utils'
import Badge from '../components/Badge.vue'

const router = useRouter()
const data = ref(null)
const loading = ref(false)

const channels = computed(() => data.value?.channels || [])
const base = computed(() => data.value?.publicBaseUrl || '')
const counterEntries = computed(() => Object.entries(data.value?.counters || {}))
const scenesOf = (channel) => {
  const cap = (data.value?.capabilities?.channels || []).find(c => c.channel === channel)
  return cap?.scenes || []
}

function modeNoticeClass(mode) {
  if (mode === 'REAL') return 'notice-warn'
  if (mode === 'SANDBOX') return 'notice-info'
  return 'notice-purple'
}

async function load() {
  loading.value = true
  try {
    data.value = await api('/overview')
  } catch (e) {
    /* handled by api */
  } finally {
    loading.value = false
  }
}

function logout() {
  setToken('')
  router.replace('/login')
}

onMounted(load)
</script>
