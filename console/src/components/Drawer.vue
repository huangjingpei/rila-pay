<template>
  <Teleport to="body">
    <div class="drawer-mask" @click="$emit('close')"></div>
    <aside class="drawer">
      <div class="drawer-head">
        <div class="grow"><slot name="header" /></div>
        <button class="icon-btn close-x" @click="$emit('close')">×</button>
      </div>
      <div class="drawer-body"><slot /></div>
    </aside>
  </Teleport>
</template>

<script setup>
import { onMounted, onUnmounted } from 'vue'

const emit = defineEmits(['close'])
function onKey(e) {
  if (e.key === 'Escape') emit('close')
}
onMounted(() => window.addEventListener('keydown', onKey))
onUnmounted(() => window.removeEventListener('keydown', onKey))
</script>
