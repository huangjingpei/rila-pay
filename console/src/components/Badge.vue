<template>
  <span class="badge" :class="`badge-${tone}`">
    <slot>{{ text }}</slot>
  </span>
</template>

<script setup>
import { computed } from 'vue'
import { MODE_META, STATUS_LABEL, statusTone } from '../utils'

const props = defineProps({
  kind: { type: String, default: 'status' },
  value: { type: String, default: '' }
})

const tone = computed(() => {
  if (props.kind === 'mode') return MODE_META[props.value]?.tone || 'muted'
  if (props.kind === 'status') return statusTone(props.value)
  return props.tone || 'muted'
})
const text = computed(() => {
  if (props.kind === 'mode') return `${MODE_META[props.value]?.label || props.value} ${props.value || ''}`.trim()
  if (props.kind === 'status') return STATUS_LABEL[props.value] || props.value
  return props.value
})
</script>
