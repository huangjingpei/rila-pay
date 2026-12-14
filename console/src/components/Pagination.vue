<template>
  <div class="pagination">
    <div>共 {{ total }} 条 · 第 {{ pageNo }} / {{ pages }} 页</div>
    <div class="pages">
      <button class="btn btn-sm" :disabled="pageNo <= 1" @click="$emit('change', pageNo - 1)">上一页</button>
      <button class="btn btn-sm" :disabled="pageNo >= pages" @click="$emit('change', pageNo + 1)">下一页</button>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
const props = defineProps({
  pageNo: { type: Number, default: 1 },
  pageSize: { type: Number, default: 20 },
  total: { type: Number, default: 0 }
})
defineEmits(['change'])
const pages = computed(() => Math.max(1, Math.ceil((props.total || 0) / (props.pageSize || 20))))
</script>
