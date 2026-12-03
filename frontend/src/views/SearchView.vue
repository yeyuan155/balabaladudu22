<script setup>
import { computed, reactive, ref } from 'vue'
import { api } from '../api'
import HitCard from '../components/HitCard.vue'
import { exportResultImage } from '../utils/exportImage'

defineProps({
  isAdmin: { type: Boolean, default: false }
})

const q = ref('')
const filters = reactive({ assetId: '', sheetId: '' })
const state = reactive({
  loading: false,
  error: '',
  notice: '',
  data: null,
  multi: null,
  page: 1,
  size: 10,
  exporting: false,
  exportedAt: '',
  openingKey: ''
})

const examples = ['合同编号', '张伟 北京', '2023 销售额', 'HT-2023']
const isMulti = computed(() => /[\n|]/.test(q.value.trim()))

const metaMap = computed(() => {
  const map = {}
  ;(state.data?.sheetMetas || []).forEach((m) => {
    map[m.sheetId] = m
  })
  return map
})

function columnsOf(sheetMetas, hit) {
  const meta = (sheetMetas || []).find((m) => String(m.sheetId) === String(hit.sheetId))
  return meta?.columns || []
}

const totalPages = computed(() => {
  if (!state.data) return 1
  return Math.max(1, Math.ceil(state.data.totalHits / state.data.size))
})
const activeGroup = computed(() =>
  (state.data?.groups || []).find((g) => String(g.sheetId) === String(filters.sheetId))
)

async function runSearch(page = 1) {
  const keyword = q.value.trim()
  if (!keyword) {
    state.error = '请输入关键词；多关键词请每行一个，或用 | 分隔'
    return
  }
  state.loading = true
  state.error = ''
  state.notice = ''
  try {
    if (isMulti.value) {
      state.multi = await api.multiSearch({
        text: keyword,
        size: 5,
        assetId: filters.assetId,
        tag: ''
      })
      state.data = null
    } else {
      const data = await api.search({
        q: keyword,
        page,
        size: state.size,
        assetId: filters.assetId,
        sheetId: filters.sheetId
      })
      state.data = data
      state.multi = null
      state.page = page
    }
  } catch (e) {
    state.error = e.message
    state.data = null
    state.multi = null
  } finally {
    state.loading = false
  }
}

function useExample(text) {
  q.value = text
  filters.sheetId = ''
  filters.assetId = ''
  runSearch(1)
}

function focusSheet(group) {
  filters.sheetId = group.sheetId
  runSearch(1)
}

function clearSheetFilter() {
  filters.sheetId = ''
  runSearch(1)
}

/** 用本机 WPS/Excel 打开这一整张表：只给命中关键词的单元格涂黄，光标落到第一处命中 */
async function openGroupInWps(group, keywords, focusRow) {
  const key = `${group.sheetId}`
  state.openingKey = key
  state.error = ''
  state.notice = ''
  try {
    const result = await api.openTable(group.assetId, group.sheetId, {
      keywords,
      focusRow: focusRow || 0
    })
    state.notice = result.launched
      ? `已用本机程序打开「${result.fileName}」，已高亮「${keywords.join('、')}」命中的单元格`
      : `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
  } catch (e) {
    state.error = `用 WPS 打开失败：${e.message}`
  } finally {
    state.openingKey = ''
  }
}

function firstRowOfGroup(group) {
  const hit = (state.data?.hits || []).find((item) => String(item.sheetId) === String(group.sheetId))
  return hit ? hit.rowNo : 0
}

function hitItem(hit, columns) {
  const cells = hit.cells
    .map((cell, i) => `${columns[i] || `第${i + 1}列`}：${cell}`)
    .join(' ｜ ')
  const hitCols = hit.hitColumns.length ? ` ｜ 命中列：${hit.hitColumns.join('、')}` : ''
  return {
    meta: `${hit.assetName} · ${hit.sheetName} · 第 ${hit.rowNo} 行 ｜ 得分 ${hit.score.toFixed(1)}${hitCols}`,
    cells
  }
}

function buildPayload() {
  if (state.multi) {
    return {
      title: `表格库检索结果（${state.multi.queryCount} 个关键词）`,
      meta: `累计命中 ${state.multi.totalHits} 行 ｜ ${state.multi.costMs} ms ｜ ${state.exportedAt}`,
      keywords: (state.multi.items || []).flatMap((item) => item.keywords || []),
      blocks: state.multi.items.map((item, index) => ({
        heading: `${index + 1}. ${item.query}`,
        meta: `命中 ${item.totalHits} 行 / ${item.totalSheets} 张表 ｜ ${item.costMs} ms`,
        keywords: item.keywords,
        items: item.hits.map((hit) => hitItem(hit, columnsOf(item.sheetMetas, hit)))
      }))
    }
  }
  const data = state.data
  return {
    title: '表格库检索结果',
    meta: `关键词：${data.query} ｜ 命中 ${data.totalHits} 行 / ${data.totalSheets} 张表 ｜ ${data.costMs} ms ｜ ${state.exportedAt}`,
    keywords: data.keywords,
    blocks: [
      {
        heading: `关键词：${data.query}`,
        meta: `命中 ${data.totalHits} 行 / ${data.totalSheets} 张表`,
        keywords: data.keywords,
        items: data.hits.map((hit) => hitItem(hit, metaMap.value[hit.sheetId]?.columns || []))
      }
    ]
  }
}

async function exportImage() {
  if (!state.data && !state.multi) return
  state.exporting = true
  state.notice = ''
  try {
    state.exportedAt = new Date().toLocaleString('zh-CN', { hour12: false })
    const result = await exportResultImage(buildPayload(), `检索结果_${Date.now()}.png`)
    state.notice = result.copied
      ? `长图已下载（${result.width}×${result.height}），并已复制到剪贴板，可直接粘贴`
      : `长图已下载（${result.width}×${result.height}），浏览器未允许写入剪贴板，未能自动复制`
  } catch (e) {
    state.error = `导出图片失败：${e.message}`
  } finally {
    state.exporting = false
  }
}
</script>

<template>
  <section class="panel search-bar">
    <div class="input-row">
      <textarea
        v-model="q"
        rows="2"
        placeholder="单关键词直接搜；多个关键词每行一个（或用 | 分隔），会分别检索并依次排开"
        @keydown.ctrl.enter.prevent="runSearch(1)"
      ></textarea>
      <button class="btn primary" :disabled="state.loading" @click="runSearch(1)">
        <span v-if="state.loading" class="spinner"></span>
        <span v-else>检索</span>
      </button>
    </div>
    <div class="examples">
      <span class="muted">试试：</span>
      <button v-for="item in examples" :key="item" class="chip" @click="useExample(item)">{{ item }}</button>
      <span class="muted tip">Ctrl + Enter 提交</span>
    </div>
    <p v-if="state.error" class="error">{{ state.error }}</p>
  </section>

  <div class="toolbar" v-if="(state.data && state.data.hits.length) || (state.multi && state.multi.items.length)">
    <button class="btn" :disabled="state.exporting" @click="exportImage">
      <span v-if="state.exporting" class="spinner"></span>
      <span v-else>导出长图（并复制）</span>
    </button>
    <span v-if="state.notice" class="notice-text">{{ state.notice }}</span>
  </div>

  <!-- 单关键词结果 -->
  <div v-if="state.data" class="capture-root">
    <div class="capture-head">
      <h3>表格库检索结果</h3>
      <span class="muted">
        关键词：{{ state.data.query }} ｜ 命中 {{ state.data.totalHits }} 行 / {{ state.data.totalSheets }} 张表
        <template v-if="state.exportedAt"> ｜ 导出时间：{{ state.exportedAt }}</template>
      </span>
    </div>

    <section class="result-head">
      <div>
        命中 <b>{{ state.data.totalHits }}</b> 行，涉及 <b>{{ state.data.totalSheets }}</b> 张表，耗时
        {{ state.data.costMs }} ms
        <span v-if="state.data.truncated" class="warn">（候选行已达上限，结果可能不完整）</span>
      </div>
      <div v-if="activeGroup" class="filter-tip">
        已筛选：{{ activeGroup.assetName }} · {{ activeGroup.sheetName }}
        <button class="btn text" @click="clearSheetFilter">取消</button>
      </div>
    </section>

    <section v-if="state.data.groups.length" class="groups">
      <div
        v-for="group in state.data.groups"
        :key="group.sheetId"
        class="group"
        :class="{ active: String(group.sheetId) === String(filters.sheetId) }"
      >
        <button class="group-main" @click="focusSheet(group)">
          <div class="group-title">
            <strong>{{ group.assetName }}</strong>
            <span class="muted">· {{ group.sheetName }}</span>
          </div>
          <div class="group-meta">
            {{ group.hitCount }} 行命中
            <template v-if="group.hitColumns.length">
              ｜命中列：{{ group.hitColumns.join('、') }}
            </template>
          </div>
        </button>
        <button
          v-if="isAdmin"
          class="btn text group-open no-capture"
          :disabled="state.openingKey === String(group.sheetId)"
          @click="openGroupInWps(group, state.data.keywords, firstRowOfGroup(group))"
        >
          <span v-if="state.openingKey === String(group.sheetId)" class="spinner"></span>
          <span v-else>用 WPS 打开</span>
        </button>
      </div>
    </section>

    <section v-if="state.data.hits.length" class="hits">
      <HitCard
        v-for="hit in state.data.hits"
        :key="hit.rowId"
        :hit="hit"
        :columns="metaMap[hit.sheetId]?.columns || []"
        :keywords="state.data.keywords"
        :allow-open="isAdmin"
        :open-as-block="!isAdmin"
      />
      <div class="pager">
        <button class="btn no-capture" :disabled="state.page <= 1" @click="runSearch(state.page - 1)">上一页</button>
        <span class="muted">{{ state.page }} / {{ totalPages }}</span>
        <button class="btn no-capture" :disabled="state.page >= totalPages" @click="runSearch(state.page + 1)">下一页</button>
      </div>
    </section>

    <div v-else-if="!state.loading" class="panel empty">
      没有找到命中的行。可以换一个关键词，或先用「表格库」确认文件已经解析为 READY。
    </div>
  </div>

  <!-- 多关键词结果：依次排开 -->
  <div v-if="state.multi" class="capture-root">
    <div class="capture-head">
      <h3>表格库检索结果（{{ state.multi.queryCount }} 个关键词）</h3>
      <span class="muted">
        累计命中 {{ state.multi.totalHits }} 行 ｜ 耗时 {{ state.multi.costMs }} ms
        <template v-if="state.exportedAt"> ｜ 导出时间：{{ state.exportedAt }}</template>
      </span>
    </div>

    <section v-for="(item, index) in state.multi.items" :key="item.query" class="multi-block">
      <header class="multi-head">
        <span class="seq">{{ index + 1 }}</span>
        <span class="multi-key">{{ item.query }}</span>
        <span class="muted">
          命中 {{ item.totalHits }} 行 / {{ item.totalSheets }} 张表 ｜ {{ item.costMs }} ms
        </span>
        <span v-if="!item.hits.length" class="tag light">无命中</span>
      </header>
      <div v-if="item.hits.length" class="hits">
        <HitCard
          v-for="hit in item.hits"
          :key="hit.rowId"
          :hit="hit"
          :columns="columnsOf(item.sheetMetas, hit)"
          :keywords="item.keywords"
          :allow-open="isAdmin"
          :open-as-block="!isAdmin"
        />
      </div>
    </section>
  </div>
</template>

<style scoped>
.search-bar {
  padding: 18px 20px;
  margin-bottom: 18px;
}

.input-row {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}

.input-row textarea {
  flex: 1;
  padding: 12px 16px;
  font-size: 15px;
  line-height: 1.6;
  resize: vertical;
}

.input-row .btn {
  min-width: 96px;
  height: 44px;
}

.examples {
  margin-top: 12px;
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

.tip {
  margin-left: auto;
  font-size: 12px;
}

.chip {
  border: 1px solid var(--line);
  background: #fafbfc;
  color: var(--ink-2);
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 12px;
  cursor: pointer;
}

.chip:hover {
  border-color: var(--brand);
  color: var(--brand);
}

.error {
  margin: 10px 0 0;
  color: var(--danger);
  font-size: 13px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.notice-text {
  font-size: 12px;
  color: var(--ok);
}

.capture-root {
  background: var(--bg);
}

.capture-head {
  padding: 4px 2px 12px;
}

.capture-head h3 {
  margin: 0 0 4px;
  font-size: 15px;
}

.result-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  color: var(--ink-2);
  flex-wrap: wrap;
}

.result-head b {
  color: var(--ink);
}

.warn {
  color: var(--warn);
  margin-left: 6px;
}

.groups {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 10px;
  margin-bottom: 18px;
}

.group {
  position: relative;
  border: 1px solid var(--line);
  background: var(--panel);
  border-radius: 10px;
  display: flex;
  flex-direction: column;
}

.group:hover {
  border-color: #c9d2e3;
}

.group.active {
  border-color: var(--brand);
  background: var(--brand-soft);
}

.group-main {
  flex: 1;
  text-align: left;
  border: 0;
  background: transparent;
  padding: 12px 14px;
  cursor: pointer;
  font: inherit;
  color: inherit;
}

.group-open {
  align-self: flex-end;
  margin: 0 8px 6px 0;
  font-size: 12px;
}

.group-title {
  font-size: 13px;
  margin-bottom: 4px;
}

.group-meta {
  font-size: 12px;
  color: var(--ink-2);
}

.multi-block {
  margin-bottom: 22px;
}

.multi-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 13px;
  flex-wrap: wrap;
}

.seq {
  display: inline-flex;
  width: 22px;
  height: 22px;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  background: var(--brand);
  color: #fff;
  font-size: 12px;
}

.multi-key {
  font-weight: 600;
}

.tag.light {
  background: #f2f4f8;
  color: var(--ink-2);
}

.hits {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding: 8px 0 4px;
}

@media (max-width: 720px) {
  .search-bar {
    padding: 14px;
    margin-bottom: 12px;
  }

  .input-row {
    flex-direction: column;
    align-items: stretch;
  }

  .input-row textarea {
    font-size: 16px;
    padding: 10px 12px;
    min-height: 76px;
  }

  .input-row .btn {
    width: 100%;
    height: 42px;
  }

  .tip {
    margin-left: 0;
    width: 100%;
  }

  .groups {
    grid-template-columns: 1fr;
    gap: 8px;
  }

  .group-open {
    align-self: stretch;
    margin: 0 10px 8px;
    text-align: right;
  }

  .pager {
    gap: 8px;
  }
}
</style>

