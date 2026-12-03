<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { api } from '../api'

const props = defineProps({
  assetId: { type: [Number, String], required: true },
  sheetId: { type: [Number, String], required: true },
  assetName: { type: String, default: '' },
  sheetName: { type: String, default: '' },
  highlightRowNo: { type: Number, default: 0 },
  highlightRows: { type: Array, default: () => [] },
  keywords: { type: Array, default: () => [] },
  /** { 行号: [列下标...] }，用于 WPS 打开时只高亮命中的单元格 */
  hitCells: { type: Object, default: () => ({}) },
  /** 只看某一小表：给 0 表示整张表 */
  rangeFrom: { type: Number, default: 0 },
  rangeTo: { type: Number, default: 0 },
  blockLabel: { type: String, default: '' },
  /** 使用者模式：只向服务端要这一小段，不允许翻到别的小表、不给 WPS 入口 */
  locked: { type: Boolean, default: false }
})

const emit = defineEmits(['close'])

const state = reactive({
  loading: true,
  error: '',
  columns: [],
  rows: [],
  page: 1,
  size: 2000,
  total: 0
})
const bodyRef = ref(null)
const viewerRef = ref(null)
const full = ref(false)
const wps = reactive({ loading: false, note: '', error: '' })

const hitSet = computed(() => {
  const set = new Set()
  for (const rowNo of props.highlightRows) set.add(Number(rowNo))
  if (props.highlightRowNo) set.add(Number(props.highlightRowNo))
  return set
})
const hitCount = computed(() => hitSet.value.size)
const hitRowList = computed(() => [...hitSet.value].sort((a, b) => a - b).join('、'))
const pageCount = computed(() => Math.max(1, Math.ceil(state.total / state.size)))
const firstNo = computed(() => (state.rows.length ? state.rows[0].rowNo : 0))
const lastNo = computed(() => (state.rows.length ? state.rows[state.rows.length - 1].rowNo : 0))

/** 只看一张小表时，页面里也只显示这一段的行 */
const visibleRows = computed(() => {
  const from = Number(props.rangeFrom) || 0
  const to = Number(props.rangeTo) || 0
  if (!from || !to) return state.rows
  return state.rows.filter((row) => {
    const no = Number(row.rowNo)
    return no >= from && no <= to
  })
})

async function loadPage(page) {
  state.loading = true
  state.error = ''
  try {
    const data = await api.rows(props.assetId, props.sheetId, { page, size: state.size })
    state.columns = data.columns || []
    state.rows = data.rows || []
    state.total = data.total || 0
    state.page = data.page || page
  } catch (e) {
    state.error = e.message
  } finally {
    state.loading = false
  }
}

async function loadRange() {
  state.loading = true
  state.error = ''
  try {
    const data = await api.blockRows({
      assetId: props.assetId,
      sheetId: props.sheetId,
      fromRow: props.rangeFrom,
      toRow: props.rangeTo
    })
    state.columns = data.columns || []
    state.rows = data.rows || []
    state.total = data.total || 0
    state.page = 1
    state.size = Math.max(1, state.total)
  } catch (e) {
    state.error = e.message
  } finally {
    state.loading = false
  }
}

async function locate(rowNo) {
  state.loading = true
  state.error = ''
  try {
    const data = await api.locateRows(props.assetId, props.sheetId, { rowNo, size: state.size })
    state.columns = data.columns || []
    state.rows = data.rows || []
    state.total = data.total || 0
    state.page = data.page || 1
  } catch (e) {
    state.error = e.message
  } finally {
    state.loading = false
  }
}

function highlight(text) {
  if (!text) return ''
  const escaped = String(text)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
  let html = escaped
  for (const keyword of props.keywords) {
    if (!keyword) continue
    const safe = String(keyword).replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
    html = html.replace(new RegExp(safe, 'gi'), (match) => `<mark>${match}</mark>`)
  }
  return html
}

function scrollToHighlight() {
  nextTick(() => {
    const el = bodyRef.value?.querySelector('tr.is-hit')
    if (el) el.scrollIntoView({ block: 'center', behavior: 'auto' })
  })
}

async function enterFull() {
  full.value = true
  // 视口尺寸变化（尤其原生全屏）会把滚动位置重置，命中行可能被滚出可视区
  // 这里在布局稳定后重新对准首个命中行，保证全屏后高亮仍在眼前
  nextTick(() => {
    requestAnimationFrame(() => scrollToHighlight())
    setTimeout(() => scrollToHighlight(), 120)
    setTimeout(() => scrollToHighlight(), 360)
  })
  try {
    if (!document.fullscreenElement && viewerRef.value?.requestFullscreen) {
      await viewerRef.value.requestFullscreen()
    }
  } catch (e) {
    // 内嵌窗口里原生全屏可能被拒；CSS 全屏已经生效，不影响使用
  }
}

async function exitFull() {
  full.value = false
  if (document.fullscreenElement) {
    try {
      await document.exitFullscreen()
    } catch (e) {
      // ignore
    }
  }
}

function toggleFull() {
  if (full.value) exitFull()
  else enterFull()
}

/** 用本机 WPS/Excel 打开：后端复制原文件保留排版，只给命中的单元格加黄底 */
async function openInWps() {
  wps.loading = true
  wps.note = ''
  wps.error = ''
  try {
    const rowNos = [...hitSet.value].sort((a, b) => a - b)
    // hitCells: { 行号: [列下标...] }，有精确坐标就传，没有则退回关键词匹配
    const cells = rowNos
      .filter((no) => props.hitCells?.[no]?.length)
      .map((no) => `${no}:${props.hitCells[no].join(',')}`)
      .join(';')
    const cellCount = rowNos.reduce((sum, no) => sum + (props.hitCells?.[no]?.length || 0), 0)
    const result = await api.openTable(props.assetId, props.sheetId, {
      rows: rowNos,
      cells,
      keywords: props.keywords || [],
      focusRow: props.highlightRowNo || (rowNos.length ? rowNos[0] : props.rangeFrom || 0),
      fromRow: props.rangeFrom || undefined,
      toRow: props.rangeTo || undefined
    })
    if (result.launched) {
      wps.note = cellCount
        ? `已用本机程序打开「${result.fileName}」，只高亮命中的 ${cellCount} 个单元格`
        : `已用本机程序打开「${result.fileName}」，已高亮命中内容`
    } else {
      wps.note = `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
    }
  } catch (e) {
    wps.error = `用本机程序打开失败：${e.message}`
  } finally {
    wps.loading = false
  }
}

function onFullscreenChange() {
  // 用户用系统 Esc 退出原生全屏时，同步按钮与布局状态
  if (!document.fullscreenElement) {
    full.value = false
  } else {
    setTimeout(() => scrollToHighlight(), 300)
  }
}

function onKeydown(e) {
  if (e.key !== 'Escape') return
  if (full.value) exitFull()
  else emit('close')
}

onMounted(async () => {
  document.addEventListener('fullscreenchange', onFullscreenChange)
  window.addEventListener('keydown', onKeydown)
  if (props.locked && props.rangeFrom && props.rangeTo) {
    await loadRange()
    scrollToHighlight()
    return
  }
  const first = props.highlightRowNo || props.highlightRows[0] || 0
  if (first > 0) {
    await locate(first)
    scrollToHighlight()
  } else {
    await loadPage(1)
  }
})

onBeforeUnmount(() => {
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  window.removeEventListener('keydown', onKeydown)
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {})
})

async function goPage(page) {
  if (page < 1 || page > pageCount.value) return
  await loadPage(page)
  if ([...hitSet.value].some((rowNo) => rowNo >= firstNo.value && rowNo <= lastNo.value)) {
    scrollToHighlight()
  }
}
</script>

<template>
  <div class="viewer-mask" :class="{ 'is-full': full }" @click.self="emit('close')">
    <div ref="viewerRef" class="viewer" :class="{ full }">
      <header class="viewer-head">
        <div class="viewer-title">
          <h3>{{ sheetName || '工作表' }}</h3>
          <p class="muted small">
            {{ assetName }} ｜ 共 {{ state.total }} 行 ｜ 第 {{ state.page }} / {{ pageCount }} 页
            <template v-if="locked && rangeFrom">（只显示这一张小表：第 {{ rangeFrom }}–{{ rangeTo }} 行）</template>
          </p>
          <p v-if="blockLabel" class="muted small">{{ blockLabel }}</p>
          <p v-if="hitCount" class="hit-tip">已高亮本轮命中的 {{ hitCount }} 行（第 {{ hitRowList }} 行）</p>
          <p v-if="wps.note" class="wps-tip">{{ wps.note }}</p>
          <p v-if="wps.error" class="error small">{{ wps.error }}</p>
        </div>
        <div class="viewer-actions">
          <template v-if="!locked">
            <button class="btn text" :disabled="state.loading || state.page <= 1" @click="goPage(state.page - 1)">上一页</button>
            <button class="btn text" :disabled="state.loading || state.page >= pageCount" @click="goPage(state.page + 1)">下一页</button>
            <button class="btn" @click="goPage(pageCount)">跳到末尾</button>
          </template>
          <button v-if="hitCount" class="btn" title="滚动到本轮命中的第一行" @click="scrollToHighlight">跳到命中</button>
          <button
            v-if="!locked"
            class="btn"
            :disabled="wps.loading"
            title="复制原文件保留原排版，命中行加黄底后用本机 WPS/Excel 打开"
            @click="openInWps"
          >{{ wps.loading ? '正在打开…' : '用 WPS 打开' }}</button>
          <button class="btn" :title="full ? '还原为窗口大小（Esc）' : '铺满整个屏幕查看表格'" @click="toggleFull">
            {{ full ? '退出全屏' : '全屏' }}
          </button>
          <button class="btn" @click="emit('close')">关闭</button>
        </div>
      </header>

      <p v-if="state.error" class="error">{{ state.error }}</p>

      <div ref="bodyRef" class="viewer-body">
        <table class="grid">
          <thead>
            <tr>
              <th class="rowno">行号</th>
              <th v-for="(col, i) in state.columns" :key="i">{{ col }}</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="row in visibleRows"
              :key="row.rowNo"
              :class="{ 'is-hit': hitSet.has(Number(row.rowNo)), 'is-header': row.header }"
            >
              <td class="rowno">{{ row.rowNo }}</td>
              <td
                v-for="(cell, i) in state.columns"
                :key="i"
                v-html="highlight(row.cells[i])"
              ></td>
            </tr>
            <tr v-if="!visibleRows.length">
              <td :colspan="state.columns.length + 1" class="empty">没有数据</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </div>
</template>

<style scoped>
.viewer-mask {
  position: fixed;
  inset: 0;
  background: rgba(16, 24, 40, 0.45);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 30;
  padding: 24px;
}

.viewer {
  width: min(1200px, 96vw);
  height: min(760px, 90vh);
  background: #fff;
  border-radius: 14px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-shadow: 0 18px 50px rgba(16, 24, 40, 0.25);
}

/* 全屏：表格铺满整个屏幕，去掉圆角与遮罩内边距 */
.viewer-mask.is-full {
  padding: 0;
  background: #ffffff;
}

.viewer.full {
  width: 100vw;
  height: 100vh;
  border-radius: 0;
  box-shadow: none;
}

.viewer.full .grid {
  font-size: 13px;
}

.viewer.full .grid th,
.viewer.full .grid td {
  max-width: 420px;
}

/* 只给命中的单元格上色，不整行铺底；行首留一条金色标记用于定位 */
.viewer.full .grid tr.is-hit td {
  box-shadow: none;
}

.viewer.full .grid tr.is-hit td.rowno {
  box-shadow: inset 3px 0 0 #f5b301;
  font-weight: 700;
}

.viewer.full .grid tr.is-hit td.cell-hit {
  background: #ffe98a;
}

.viewer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--line);
}

.viewer-title h3 {
  margin: 0 0 4px;
  font-size: 15px;
}

.small {
  margin: 0;
  font-size: 12px;
}

.hit-tip {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--ok);
}

.wps-tip {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--brand, #2563eb);
}

.viewer-actions {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  justify-content: flex-end;
  max-width: 62%;
}

.viewer-actions .btn {
  padding: 6px 10px;
  font-size: 12px;
}

.viewer-body {
  flex: 1;
  overflow: auto;
  padding: 0 0 8px;
}

.grid {
  border-collapse: collapse;
  width: 100%;
  font-size: 12px;
}

.grid th,
.grid td {
  border: 1px solid var(--line);
  padding: 6px 8px;
  text-align: left;
  vertical-align: top;
  max-width: 260px;
  word-break: break-word;
  white-space: pre-wrap;
}

.grid thead th {
  position: sticky;
  top: 0;
  background: #ffffff;
  z-index: 3;
  font-weight: 600;
  box-shadow: inset 0 -1px 0 var(--line);
}

.grid .rowno {
  width: 56px;
  text-align: right;
  color: var(--ink-3);
  background: #fbfcfe;
  position: sticky;
  left: 0;
}

@media (max-width: 720px) {
  .viewer-mask {
    padding: 0;
    align-items: stretch;
  }

  .viewer {
    width: 100%;
    height: 100%;
    border-radius: 0;
    box-shadow: none;
  }

  .viewer-head {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
    padding: 10px 12px;
  }

  .viewer-actions {
    max-width: none;
    justify-content: flex-start;
  }

  .viewer-actions .btn {
    flex: 1 1 auto;
  }

  .grid th,
  .grid td {
    max-width: none;
    padding: 6px;
    font-size: 12px;
  }

  .grid .rowno {
    width: 40px;
  }
}
</style>

