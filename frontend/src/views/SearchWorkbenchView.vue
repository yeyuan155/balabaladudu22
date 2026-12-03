<script setup>
import { computed, ref, watch } from 'vue'
import SearchView from './SearchView.vue'
import BatchView from './BatchView.vue'

const props = defineProps({
  isAdmin: { type: Boolean, default: false }
})

const mode = ref('single')
const canBatch = computed(() => !!props.isAdmin)

watch(canBatch, (value) => {
  if (!value) mode.value = 'single'
})

const hint = computed(() =>
  mode.value === 'single' ? '' : '上传一张关键词清单（xlsx / csv），一次性批量检索并导出结果'
)
</script>

<template>
  <section class="panel mode-bar">
    <div class="segmented">
      <button :class="{ active: mode === 'single' }" @click="mode = 'single'">单条检索</button>
      <button v-if="canBatch" :class="{ active: mode === 'batch' }" @click="mode = 'batch'">批量检索</button>
    </div>
    <span class="muted small">{{ hint }}</span>
  </section>

  <SearchView v-if="mode === 'single'" :is-admin="props.isAdmin" />
  <BatchView v-else :is-admin="props.isAdmin" />
</template>

<style scoped>
.mode-bar {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 16px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.segmented {
  display: inline-flex;
  padding: 3px;
  background: #f1f4f9;
  border-radius: 8px;
}

.segmented button {
  border: 0;
  background: transparent;
  padding: 6px 16px;
  border-radius: 6px;
  font-size: 13px;
  cursor: pointer;
  color: var(--ink-2);
}

.segmented button.active {
  background: #fff;
  color: var(--brand);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(20, 40, 80, 0.12);
}
</style>
