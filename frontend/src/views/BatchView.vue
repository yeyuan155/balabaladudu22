<script setup>
import { computed, reactive, ref } from 'vue'
import { api, exportBatch, formatSize } from '../api'
import { highlight } from '../utils/highlight'

const props = defineProps({
  isAdmin: { type: Boolean, default: false }
})

const fileInput = ref(null)
const state = reactive({
  file: null,
  dragging: false,
  hitsPerKeyword: 5,
  busy: false,
  exporting: false,
  error: '',
  notice: '',
  data: null,
  activeIndex: 0,
  openingKey: ''
})

const active = computed(() => state.data?.results?.[state.activeIndex] || null)
const activeWords = computed(() =>
  (active.value?.keyword || '').split(/\s+/).filter(Boolean)
)
const missed = computed(() =>
  (state.data?.results || []).filter((item) => item.hitCount === 0).map((item) => item.keyword)
)

function onFileChange(event) {
  state.file = event.target.files?.[0] || null
}

function onDrop(event) {
  state.dragging = false
  state.file = event.dataTransfer?.files?.[0] || null
}

function buildForm() {
  const form = new FormData()
  form.append('file', state.file)
  form.append('hitsPerKeyword', String(state.hitsPerKeyword || 5))
  return form
}

async function runBatch() {
  if (!state.file) {
    state.error = '请先选择关键词清单（csv / txt / xlsx）'
    return
  }
  state.busy = true
  state.error = ''
  try {
    state.data = await api.batchSearch(buildForm())
    state.activeIndex = 0
  } catch (e) {
    state.error = e.message
    state.data = null
  } finally {
    state.busy = false
  }
}

async function download() {
  if (!state.file) {
    state.error = '文件已失效，请重新选择清单'
    return
  }
  state.exporting = true
  state.error = ''
  try {
    const { blob, fileName } = await exportBatch(buildForm())
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = fileName
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    setTimeout(() => URL.revokeObjectURL(url), 2000)
  } catch (e) {
    state.error = e.message
  } finally {
    state.exporting = false
  }
}

/** 用本机 WPS/Excel 打开这条命中所在的表：管理者开整张，使用者只开这一行所在的小表 */
async function openHitInWps(hit) {
  const key = `${hit.sheetId}-${hit.rowNo}`
  state.openingKey = key
  state.error = ''
  state.notice = ''
  try {
    if (!props.isAdmin) {
      const result = await api.openBlock({
        assetId: hit.assetId,
        sheetId: hit.sheetId,
        rowNo: hit.rowNo,
        focusRow: hit.rowNo,
        keywords: activeWords.value
      })
      state.notice = result.launched
        ? `已用本机程序打开「${result.fileName}」——${result.note}`
        : `已生成小表副本，但没能自动拉起程序；路径：${result.path}`
      return
    }
    const result = await api.openTable(hit.assetId, hit.sheetId, {
      keywords: activeWords.value,
      focusRow: hit.rowNo
    })
    state.notice = result.launched
      ? `已用本机程序打开「${result.fileName}」，定位到第 ${hit.rowNo} 行`
      : `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
  } catch (e) {
    state.error = `用 WPS 打开失败：${e.message}`
  } finally {
    state.openingKey = ''
  }
}
</script>

<template>
  <section class="panel batch-card">
    <div class="card-head">
      <h2>批量关键词检索</h2>
      <span class="muted small">清单一行一个关键词；行内用空格表示“同时满足”（AND）</span>
    </div>

    <div
      class="dropzone"
      :class="{ dragging: state.dragging }"
      @click="fileInput?.click()"
      @dragover.prevent="state.dragging = true"
      @dragleave.prevent="state.dragging = false"
      @drop.prevent="onDrop"
    >
      <input ref="fileInput" class="hidden-input" type="file" accept=".csv,.txt,.xlsx" @change="onFileChange" />
      <div v-if="state.file" class="picked">
        <strong>{{ state.file.name }}</strong>
        <span class="muted">{{ formatSize(state.file.size) }}</span>
      </div>
      <div v-else class="placeholder">
        <div class="big">＋</div>
        <p>把关键词清单拖到这里，或点击选择</p>
        <p class="muted">支持 csv / txt / xlsx，取每行第一列，最多 200 个关键词</p>
      </div>
    </div>

    <div class="actions">
      <label class="inline">
        每个关键词最多返回
        <input v-model.number="state.hitsPerKeyword" type="number" min="1" max="20" /> 行
      </label>
      <button class="btn primary" :disabled="state.busy || !state.file" @click="runBatch">
        <span v-if="state.busy" class="spinner"></span>
        <span v-else>开始检索</span>
      </button>
      <button class="btn" :disabled="state.exporting || !state.file" @click="download">
        <span v-if="state.exporting" class="spinner"></span>
        <span v-else>导出 Excel</span>
      </button>
    </div>
    <p v-if="state.error" class="error">{{ state.error }}</p>
  </section>

  <section v-if="state.data" class="summary">
    <div>
      清单 <b>{{ state.data.keywordCount }}</b> 个关键词，命中 <b>{{ state.data.matchedKeywords }}</b> 个，累计
      <b>{{ state.data.totalHits }}</b> 行，耗时 {{ state.data.costMs }} ms
    </div>
    <div v-if="state.notice" class="notice-text">{{ state.notice }}</div>
    <div v-if="missed.length" class="missed">
      <span class="muted">未命中：</span>
      <span v-for="kw in missed" :key="kw" class="tag light">{{ kw }}</span>
    </div>
  </section>

  <section v-if="state.data" class="lists">
    <div class="panel list-card">
      <table class="grid">
        <thead>
          <tr>
            <th class="idx">#</th>
            <th>关键词</th>
            <th class="num">命中行</th>
            <th class="num">涉及表</th>
            <th class="num">最高分</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="(item, index) in state.data.results"
            :key="item.keyword"
            :class="{ active: index === state.activeIndex, zero: item.hitCount === 0 }"
            @click="state.activeIndex = index"
          >
            <td class="idx">{{ index + 1 }}</td>
            <td>{{ item.keyword }}</td>
            <td class="num">{{ item.hitCount }}</td>
            <td class="num">{{ item.sheetCount }}</td>
            <td class="num">{{ item.bestScore ? item.bestScore.toFixed(1) : '-' }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="panel list-card detail">
      <div class="card-head">
        <h2>「{{ active?.keyword }}」的命中明细</h2>
        <span class="muted small">点左侧任一行切换关键词</span>
      </div>
      <div v-if="active && active.hits.length" class="hit-list">
        <article v-for="hit in active.hits" :key="hit.rowId" class="hit">
          <header class="hit-head">
            <div class="hit-title">
              <span class="tag">{{ hit.assetName }}</span>
              <span class="muted">{{ hit.sheetName }}</span>
              <span class="muted">第 {{ hit.rowNo }} 行</span>
              <span v-if="hit.header" class="tag header-tag">表头命中</span>
            </div>
            <div class="hit-cols">
              <span class="muted">{{ hit.score.toFixed(1) }} 分 ｜ 命中列：</span>
              <span v-for="col in hit.hitColumns" :key="col" class="tag light">{{ col }}</span>
              <button
                class="btn text"
                :disabled="state.openingKey === `${hit.sheetId}-${hit.rowNo}`"
                @click="openHitInWps(hit)"
              >
                <span v-if="state.openingKey === `${hit.sheetId}-${hit.rowNo}`" class="spinner"></span>
                <span v-else>用 WPS 打开</span>
              </button>
            </div>
          </header>
          <p class="cells" v-html="highlight(hit.cells.join(' ｜ '), activeWords)"></p>
        </article>
      </div>
      <div v-else class="empty small-empty">这个关键词没有命中任何行</div>
    </div>
  </section>
</template>

<style scoped>
.batch-card {
  padding: 18px 20px;
  margin-bottom: 18px;
}

.card-head {
  display: flex;
  align-items: baseline;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.card-head h2 {
  margin: 0;
  font-size: 15px;
}

.small {
  font-size: 12px;
}

.dropzone {
  border: 1.5px dashed #ccd5e3;
  border-radius: 12px;
  padding: 22px;
  text-align: center;
  cursor: pointer;
  background: #fafbfd;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.dropzone.dragging,
.dropzone:hover {
  border-color: var(--brand);
  background: var(--brand-soft);
}

.hidden-input {
  display: none;
}

.placeholder .big {
  font-size: 22px;
  color: var(--brand);
}

.placeholder p {
  margin: 4px 0 0;
  font-size: 13px;
}

.picked {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  font-size: 13px;
}

.actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
  flex-wrap: wrap;
}

.inline {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--ink-2);
}

.inline input {
  width: 64px;
}

.actions .btn.primary {
  margin-left: auto;
  min-width: 110px;
}

.error {
  margin: 10px 0 0;
  color: var(--danger);
  font-size: 13px;
}

.summary {
  margin-bottom: 12px;
  color: var(--ink-2);
  font-size: 13px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.summary b {
  color: var(--ink);
}

.missed {
  display: flex;
  gap: 6px;
  align-items: center;
  flex-wrap: wrap;
}

.tag.light {
  background: #f2f4f8;
  color: var(--ink-2);
}

.lists {
  display: grid;
  grid-template-columns: minmax(320px, 420px) 1fr;
  gap: 14px;
  align-items: start;
}

.list-card {
  padding: 12px 14px;
  overflow: hidden;
}

table.grid td.num,
table.grid th.num {
  text-align: right;
  white-space: nowrap;
}

.idx {
  width: 44px;
  color: var(--ink-2);
}

table.grid tbody tr {
  cursor: pointer;
}

table.grid tr.active td {
  background: var(--brand-soft);
}

table.grid tr.zero td {
  color: #9aa4b2;
}

.detail .hit-list {
  max-height: 560px;
  overflow: auto;
  display: flex;
  flex-direction: column;
}

.hit {
  border-bottom: 1px solid var(--line);
  padding: 10px 0;
}

.hit-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12px;
}

.hit-title {
  display: flex;
  align-items: center;
  gap: 6px;
}

.header-tag {
  background: #fff4e5;
  color: var(--warn);
}

.cells {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--ink);
  word-break: break-all;
}

.small-empty {
  padding: 28px 12px;
  font-size: 13px;
}

@media (max-width: 900px) {
  .lists {
    grid-template-columns: 1fr;
  }

  .detail .hit-list {
    max-height: none;
  }
}
</style>
