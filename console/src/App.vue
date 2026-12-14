<template>
  <router-view />
  <div class="toast-stack">
    <div v-for="t in toasts" :key="t.id" class="toast-item" :class="t.type" @click="dismissToast(t.id)">
      <div class="grow">
        <div v-if="t.title" style="font-weight:650;margin-bottom:2px">{{ t.title }}</div>
        <div style="word-break:break-word">{{ t.message }}</div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { toasts, dismissToast } from './toast'

const router = useRouter()
function onLogout() {
  if (router.currentRoute.value.path !== '/login') {
    router.replace('/login')
  }
}
onMounted(() => window.addEventListener('console:logout', onLogout))
onUnmounted(() => window.removeEventListener('console:logout', onLogout))
</script>
