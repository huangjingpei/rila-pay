<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <div class="brand-logo" style="width:42px;height:42px;font-size:20px">R</div>
        <div>
          <div style="font-weight:750;font-size:17px">Rilapay</div>
          <div class="muted" style="font-size:12px">支付运营控制台</div>
        </div>
      </div>
      <h1 class="login-title">登录控制台</h1>
      <p class="login-desc">输入服务端配置的 <span class="code-inline">CONSOLE_ADMIN_TOKEN</span> 访问订单、退款、资金与对账能力。</p>
      <form @submit.prevent="submit">
        <div class="field" style="margin-bottom:14px">
          <label for="token">访问令牌</label>
          <input id="token" v-model.trim="token" class="input" type="password" autocomplete="current-password"
                 placeholder="粘贴控制台访问令牌" autofocus />
        </div>
        <div v-if="error" class="form-error" style="margin-bottom:12px">{{ error }}</div>
        <button class="btn btn-primary btn-block" type="submit" :disabled="loading || !token">
          <span v-if="loading" class="spinner" style="border-top-color:#fff;border-color:rgba(255,255,255,.35);border-top-color:#fff"></span>
          {{ loading ? '验证中…' : '进入控制台' }}
        </button>
      </form>
      <div class="login-tip">
        令牌保存在服务器 <span class="code-inline">/opt/rilapay/config/rilapay.env</span> 的
        <span class="code-inline">CONSOLE_ADMIN_TOKEN</span> 一项，本地对应
        <span class="code-inline">backend/config/rilapay.env</span>。令牌仅保存在本机浏览器，不会写入代码仓库。
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, setToken } from '../api'

const route = useRoute()
const router = useRouter()
const token = ref('')
const loading = ref(false)
const error = ref('')

async function submit() {
  if (!token.value) return
  loading.value = true
  error.value = ''
  try {
    setToken(token.value)
    await api('/session')
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
      ? route.query.redirect : '/'
    router.replace(redirect)
  } catch (e) {
    setToken('')
    error.value = e.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>
