<template>
  <button class="btn btn-sm" type="button" @click="doCopy">{{ copied ? '已复制' : label }}</button>
</template>

<script setup>
import { ref } from 'vue'
import { copyText } from '../utils'

const props = defineProps({
  text: { type: String, default: '' },
  label: { type: String, default: '复制' }
})
const copied = ref(false)
let timer = null
async function doCopy() {
  await copyText(props.text || '')
  copied.value = true
  clearTimeout(timer)
  timer = setTimeout(() => (copied.value = false), 1400)
}
</script>
