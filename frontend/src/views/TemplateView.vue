<script setup>
import { computed, reactive, ref } from 'vue'
import { api, exportSheet } from '../api'
import { saveBlob } from '../utils/download'
import SheetViewer from '../components/SheetViewer.vue'
import { exportResultImage } from '../utils/exportImage'

const PLACEHOLDER = `正确完整的科目名称：经济学基础
1题：边际理论能
2题：要素市场的
3题：序数效用论
4题：一个企业的
5题：政府对排放`

const DEMO = `填写模板！

正确完整的科目名称：客户合同台账
1题：张伟
2题：128000
3题：李娜`

const props = defineProps({
  user: { type: Object, default: null }
})

const isAdmin = computed(() => !!props.user && props.user.role === 'ADMIN')

const text = ref('')
const state = reactive({
  loading: false,
  error: '',
  notice: '',
  data: null,
  exporting: false,
  exportedAt: '',
  exportingSheet: '',
  openingSheet: '',
  openingBlock: '',
  showBlocks: ''
})

/* ---- 逐题匹配：每题一个输入框 + 科目名称 ---- */
const subject = ref('')
let qSeq = 0
const questionRows = ref([{ id: ++qSeq, text: '' }])
const answers = reactive({ loading: false, error: '', data: null, copied: '', openingWps: false })
const showText = ref(false)

/* ---- 逐题匹配结果里的那张小表（整张画出来，和模板检索一致） ---- */
const blockView = reactive({ loading: false, error: '', columns: [], rows: [] })

const answerItems = computed(() => answers.data?.items || [])
const answeredCount = computed(() => answerItems.value.filter((item) => item.found).length)

/** 行号 -> 命中列下标 / 答案列下标，用于给小表单元格上色 */
const rowMarks = computed(() => {
  const data = answers.data
  const map = {}
  if (!data) return map
  const cols = blockView.columns || []
  for (const item of data.items || []) {
    if (!item.found) continue
    const entry = map[item.rowNo] || (map[item.rowNo] = { hit: [], answer: -1, nos: [] })
    if (!entry.nos.includes(item.no)) entry.nos.push(item.no)
    const source = item.columns && item.columns.length ? item.columns : cols
    for (const name of item.hitColumns || []) {
      let idx = cols.indexOf(name)
      if (idx < 0) idx = source.indexOf(name)
      if (idx >= 0 && !entry.hit.includes(idx)) entry.hit.push(idx)
    }
    if (item.answerColumn) {
      let idx = cols.indexOf(item.answerColumn)
      if (idx < 0) idx = source.indexOf(item.answerColumn)
      if (idx >= 0) entry.answer = idx
    }
  }
  return map
})

async function loadBlockTable(data) {
  blockView.columns = []
  blockView.rows = []
  blockView.error = ''
  if (!data || !data.sheetId || !data.blockStart) return
  blockView.loading = true
  try {
    const page = await api.blockRows({
      assetId: data.assetId,
      sheetId: data.sheetId,
      fromRow: data.blockStart,
      toRow: data.blockEnd
    })
    blockView.columns = page.columns || []
    blockView.rows = page.rows || []
  } catch (e) {
    blockView.error = `这张小表没能显示出来：${e.message}`
  } finally {
    blockView.loading = false
  }
}

/** 用本机 WPS/Excel 打开这张小表，只高亮答案与题干单元格 */
async function openAnswerBlockInWps() {
  const data = answers.data
  if (!data || !data.sheetId) return
  answers.openingWps = true
  answers.error = ''
  try {
    const rows = answerItems.value.filter((item) => item.found && item.blockNo === data.blockNo)
    const rowNos = rows.map((item) => item.rowNo)
    const mark = rowMarks.value
    const cells = Object.keys(mark)
      .filter((no) => mark[no]?.hit.length || mark[no]?.answer >= 0)
      .map((no) => {
        const entry = mark[no]
        const all = [...new Set([...(entry.hit || []), ...(entry.answer >= 0 ? [entry.answer] : [])])]
        return `${no}:${all.join(',')}`
      })
      .join(';')
    const keywords = answerItems.value.map((item) => item.question)
    if (!isAdmin.value) {
      // 使用者：只把这一张小表做成新工作簿，表里其它卷子不会跟着带出去
      const result = await api.openBlock({
        assetId: data.assetId,
        sheetId: data.sheetId,
        fromRow: data.blockStart,
        toRow: data.blockEnd,
        keywords,
        focusRow: data.blockStart,
        label: `小表${data.blockNo}`
      })
      answers.copied = result.launched
        ? `已用本机程序打开「${result.fileName}」——${result.note}`
        : `已生成小表副本，但没能自动拉起程序；路径：${result.path}`
      return
    }
    const result = await api.openTable(data.assetId, data.sheetId, {
      rows: rowNos,
      cells,
      keywords,
      focusRow: data.blockStart,
      fromRow: data.blockStart,
      toRow: data.blockEnd
    })
    answers.copied = result.launched
      ? `已用本机程序打开「${result.fileName}」，定位到小表 ${data.blockNo}`
      : `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
  } catch (e) {
    answers.error = `用 WPS 打开失败：${e.message}`
  } finally {
    answers.openingWps = false
  }
}

function addQuestion() {
  if (questionRows.value.length >= 30) {
    answers.error = '一次最多 30 道题'
    return
  }
  questionRows.value.push({ id: ++qSeq, text: '' })
}

function removeQuestion(id) {
  if (questionRows.value.length <= 1) {
    questionRows.value[0].text = ''
    return
  }
  questionRows.value = questionRows.value.filter((row) => row.id !== id)
}

function clearQuestions() {
  questionRows.value = [{ id: ++qSeq, text: '' }]
  answers.data = null
  answers.error = ''
  answers.copied = ''
  blockView.columns = []
  blockView.rows = []
  blockView.error = ''
}

async function runAnswers() {
  const name = subject.value.trim()
  if (!name) {
    answers.error = '请先填写科目名称'
    return
  }
  const questions = questionRows.value.map((row) => row.text.trim()).filter(Boolean)
  if (!questions.length) {
    answers.error = '请至少填写一道题的题干'
    return
  }
  answers.loading = true
  answers.error = ''
  answers.copied = ''
  try {
    answers.data = await api.templateAnswers({ subject: name, questions })
    await loadBlockTable(answers.data)
  } catch (e) {
    answers.error = e.message
    answers.data = null
    blockView.columns = []
    blockView.rows = []
  } finally {
    answers.loading = false
  }
}

async function copyAnswers() {
  const lines = answerItems.value.map((item) =>
    item.found ? `${item.no}. ${item.answer}` : `${item.no}. （未命中）`
  )
  try {
    await navigator.clipboard.writeText(lines.join('\n'))
    answers.copied = `已复制 ${lines.length} 条答案`
  } catch (e) {
    answers.copied = '浏览器没允许写剪贴板，请手动选中复制'
  }
}

function answerSource(item) {
  if (!item.found) return ''
  return `${item.assetName} › ${item.sheetName} · 小表 ${item.blockNo} · 第 ${item.rowNo} 行`
}

const viewer = reactive({
  open: false,
  assetId: null,
  sheetId: null,
  assetName: '',
  sheetName: '',
  rowNo: 0,
  rowNos: [],
  hitCells: {},
  keywords: [],
  rangeFrom: 0,
  rangeTo: 0,
  blockLabel: ''
})

const rows = computed(() => state.data?.rows || [])
const sheets = computed(() => state.data?.sheets || [])
const finalBlock = computed(() => state.data?.finalBlock || null)
const finalSheet = computed(() => sheets.value[0] || null)
const finalCovered = computed(() => new Set(rows.value.map((row) => row.no)).size)
const questionCount = computed(() => (state.data?.questions || []).length)

async function run() {
  if (!text.value.trim()) {
    state.error = '请把模板内容粘进来（「科目名称：xxx」+「1题：关键词」）'
    return
  }
  state.loading = true
  state.error = ''
  state.notice = ''
  try {
    state.data = await api.templateSearch({ text: text.value })
  } catch (e) {
    state.error = e.message
    state.data = null
  } finally {
    state.loading = false
  }
}

function fillDemo() {
  text.value = DEMO
  run()
}

function summary(cells) {
  const parts = (cells || []).filter((cell) => cell && String(cell).trim())
  const joined = parts.join(' · ')
  return joined.length > 90 ? joined.slice(0, 90) + '…' : joined
}

function rowsOfSheet(sheetId) {
  return rows.value.filter((item) => String(item.sheetId) === String(sheetId))
}

/** 把「命中列名」换算成列下标：{ 行号: [列下标...] }，用于 WPS 只高亮单元格 */
function hitCellMap(sheetRows) {
  const map = {}
  for (const item of sheetRows) {
    const all = item.columns || []
    const hit = (item.hitColumns || [])
      .map((name) => all.indexOf(name))
      .filter((index) => index >= 0)
    if (hit.length) {
      map[item.rowNo] = hit
    }
  }
  return map
}

function keywordList(sheetRows) {
  return [...new Set(sheetRows.map((item) => item.keyword).filter(Boolean))]
}

function openRow(row) {
  const sheetRows = rowsOfSheet(row.sheetId)
  viewer.assetId = row.assetId
  viewer.sheetId = row.sheetId
  viewer.assetName = row.assetName
  viewer.sheetName = row.sheetName
  viewer.rowNo = row.rowNo
  viewer.rowNos = sheetRows.map((item) => item.rowNo)
  viewer.hitCells = hitCellMap(sheetRows)
  viewer.keywords = keywordList(sheetRows)
  viewer.rangeFrom = finalBlock.value ? finalBlock.value.startRowNo : 0
  viewer.rangeTo = finalBlock.value ? finalBlock.value.endRowNo : 0
  viewer.blockLabel = row.blockNo
    ? `小表 ${row.blockNo}「${row.blockCaption}」 · 第 ${row.blockStart}–${row.blockEnd} 行 · 命中第 ${row.rowNo} 行`
    : `命中第 ${row.rowNo} 行`
  viewer.open = true
}

function openSheetBrief(sheet) {
  const sheetRows = rowsOfSheet(sheet.sheetId)
  const first = sheetRows[0]
  viewer.assetId = sheet.assetId
  viewer.sheetId = sheet.sheetId
  viewer.assetName = sheet.assetName
  viewer.sheetName = sheet.sheetName
  viewer.rowNo = first ? first.rowNo : 0
  viewer.rowNos = sheetRows.map((item) => item.rowNo)
  viewer.hitCells = hitCellMap(sheetRows)
  viewer.keywords = keywordList(sheetRows)
  viewer.rangeFrom = finalBlock.value ? finalBlock.value.startRowNo : 0
  viewer.rangeTo = finalBlock.value ? finalBlock.value.endRowNo : 0
  viewer.blockLabel = first && first.blockNo
    ? `首次命中在小表 ${first.blockNo}「${first.blockCaption}」（第 ${first.blockStart}–${first.blockEnd} 行）`
    : ''
  viewer.open = true
}

async function downloadSheet(sheet) {
  state.exportingSheet = String(sheet.sheetId)
  state.notice = ''
  state.error = ''
  try {
    const row = rowsOfSheet(sheet.sheetId)[0]
    const result = await exportSheet(sheet.assetId, sheet.sheetId, row ? row.rowId : null)
    saveBlob(result.blob, result.fileName)
    state.notice = `已导出「${result.fileName}」，只含这一张工作表`
  } catch (e) {
    state.error = `导出该表失败：${e.message}`
  } finally {
    state.exportingSheet = ''
  }
}

function toggleBlocks(sheetId) {
  state.showBlocks = state.showBlocks === String(sheetId) ? '' : String(sheetId)
}

/** 最终小表入口：直接按小表范围打开 */
function openFinalWps() {
  if (finalSheet.value && finalBlock.value) {
    openBlockInWps(finalSheet.value, finalBlock.value)
  }
}

function openFinalViewer() {
  const first = rows.value[0]
  if (first) {
    openRow(first)
  }
}

/** 用本机 WPS/Excel 打开整张表：保留原排版，只给命中内容的单元格加黄底 */
async function openSheetInWps(sheet) {
  state.openingSheet = String(sheet.sheetId)
  state.notice = ''
  state.error = ''
  try {
    const sheetRows = rowsOfSheet(sheet.sheetId)
    const rowNos = sheetRows.map((item) => item.rowNo)
    const cellMap = hitCellMap(sheetRows)
    const cells = rowNos
      .filter((no) => cellMap[no]?.length)
      .map((no) => `${no}:${cellMap[no].join(',')}`)
      .join(';')
    const cellCount = rowNos.reduce((sum, no) => sum + (cellMap[no]?.length || 0), 0)
    const firstHit = rowNos.length ? Math.min(...rowNos) : 0
    const result = await api.openTable(sheet.assetId, sheet.sheetId, {
      rows: rowNos,
      cells,
      keywords: keywordList(sheetRows),
      focusRow: firstHit
    })
    state.notice = result.launched
      ? cellCount
        ? `已用本机程序打开「${result.fileName}」，只高亮命中的 ${cellCount} 个单元格`
        : `已用本机程序打开「${result.fileName}」，已高亮命中内容`
      : `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
  } catch (e) {
    state.error = `用 WPS 打开失败：${e.message}`
  } finally {
    state.openingSheet = ''
  }
}

/** 点小表：用本机 WPS/Excel 打开该表并定位到这张小表，只高亮小表范围内的命中内容 */
async function openBlockInWps(sheet, block) {
  state.openingBlock = `${sheet.sheetId}-${block.no}`
  state.notice = ''
  state.error = ''
  try {
    const sheetRows = rowsOfSheet(sheet.sheetId)
    const blockRows = sheetRows.filter((item) => item.blockNo === block.no)
    const rowNos = blockRows.map((item) => item.rowNo)
    const cellMap = hitCellMap(blockRows)
    const cells = rowNos
      .filter((no) => cellMap[no]?.length)
      .map((no) => `${no}:${cellMap[no].join(',')}`)
      .join(';')
    // 关键词取整张表的（模板里 5 个词都要亮），范围限定在这张小表的行区间
    if (!isAdmin.value) {
      // 使用者：只把这张小表做成新工作簿，别的卷子不会带出去
      const result = await api.openBlock({
        assetId: sheet.assetId,
        sheetId: sheet.sheetId,
        fromRow: block.startRowNo,
        toRow: block.endRowNo,
        keywords: keywordList(sheetRows),
        focusRow: block.startRowNo,
        label: `小表${block.no}`
      })
      state.notice = result.launched
        ? `已用本机程序打开「${result.fileName}」——${result.note}`
        : `已生成小表副本，但没能自动拉起程序；路径：${result.path}`
      return
    }
    const result = await api.openTable(sheet.assetId, sheet.sheetId, {
      rows: rowNos,
      cells,
      keywords: keywordList(sheetRows),
      focusRow: block.startRowNo,
      fromRow: block.startRowNo,
      toRow: block.endRowNo
    })
    state.notice = result.launched
      ? `已用本机程序打开「${result.fileName}」，定位到小表 ${block.no}「${block.caption}」第 ${block.startRowNo} 行`
      : `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
  } catch (e) {
    state.error = `打开小表失败：${e.message}`
  } finally {
    state.openingBlock = ''
  }
}

function hitItem(row) {
  const cells = (row.cells || []).map((cell, i) => `${row.columns[i] || `第${i + 1}列`}：${cell}`).join(' ｜ ')
  const block = row.blockNo ? ` ｜ 小表 ${row.blockNo}「${row.blockCaption}」第 ${row.blockStart}–${row.blockEnd} 行` : ''
  const hitCols = row.hitColumns?.length ? ` ｜ 命中列：${row.hitColumns.join('、')}` : ''
  return {
    meta: `${row.assetName} · ${row.sheetName} · 第 ${row.rowNo} 行 ｜ 得分 ${row.score.toFixed(1)}${block}${hitCols}`,
    cells
  }
}

async function exportImage() {
  if (!state.data) return
  state.exporting = true
  state.notice = ''
  try {
    state.exportedAt = new Date().toLocaleString('zh-CN', { hour12: false })
    const data = state.data
    const payload = {
      title: `模板检索结果 · ${data.subject}`,
      meta: `科目：${data.subject} ｜ 定位 ${data.tables.length} 处 ｜ 命中 ${rows.value.length} 行 ｜ 耗时 ${data.costMs} ms ｜ ${state.exportedAt}`,
      keywords: data.questions.map((item) => item.keyword),
      blocks: data.questions.map((item) => ({
        heading: `${item.no}. ${item.keyword}`,
        meta: `${item.hitCount} 行命中`,
        keywords: [item.keyword],
        items: item.hits.map((hit) => hitItem({
          ...hit,
          columns: data.sheetMetas.find((m) => String(m.sheetId) === String(hit.sheetId))?.columns || []
        }))
      }))
    }
    const result = await exportResultImage(payload, `模板检索_${data.subject}_${Date.now()}.png`)
    state.notice = result.copied
      ? `长图已下载（${result.width}×${result.height}），并已复制到剪贴板`
      : `长图已下载（${result.width}×${result.height}），浏览器未允许写入剪贴板`
  } catch (e) {
    state.error = `导出图片失败：${e.message}`
  } finally {
    state.exporting = false
  }
}
</script>

<template>
<section v-if="!showText" class="panel tpl-card">
    <div class="card-head">
      <h2>逐题匹配</h2>
      <button class="btn text" @click="showText = true">改用整段模板粘贴</button>
    </div>

    <div class="q-rows">
      <div v-for="(row, index) in questionRows" :key="row.id" class="q-row">
        <input
          v-model="row.text"
          type="text"
          class="q-input"
          :placeholder="`请输入第${index + 1}题题干以便匹配卷纸`"
          @keyup.enter="runAnswers"
        />
        <button
          v-if="index > 0"
          class="btn text danger"
          tabindex="-1"
          @click="removeQuestion(row.id)"
        >
          删除
        </button>
      </div>
    </div>

    <div class="q-actions">
      <button class="btn add-row" @click="addQuestion">新增</button>
      <button class="btn clear-all" @click="clearQuestions">清空</button>
    </div>

    <div class="subject-row">
      <input v-model="subject" type="text" placeholder="请输入科目名称以便匹配卷纸" @keyup.enter="runAnswers" />
    </div>
    <button class="btn primary query-btn" :disabled="answers.loading" @click="runAnswers">
      <span v-if="answers.loading" class="spinner"></span>
      <span v-else>查询</span>
    </button>

    <p v-if="answers.error" class="error">{{ answers.error }}</p>

    <div v-if="answers.data" class="result answer-result">
      <div class="result-head">
        <h3>逐题匹配结果</h3>
        <span class="muted">
          科目：{{ answers.data.subject }} ｜ 命中 {{ answeredCount }}/{{ answerItems.length }} 题 ｜
          定位 {{ answers.data.tableCount }} 处 ｜ 耗时 {{ answers.data.costMs }} ms
        </span>
        <button class="btn text" @click="copyAnswers">复制全部答案</button>
      </div>

      <p v-if="answers.copied" class="notice-text">{{ answers.copied }}</p>
      <p v-if="answers.data.hint" class="hint-line">{{ answers.data.hint }}</p>

      <!-- 命中的那张小表：和模板检索一样，直接显示整张小表 -->
      <section v-if="answers.data.blockNo" class="final-block">
        <div class="final-main">
          <strong>最终命中：小表 {{ answers.data.blockNo }}「{{ answers.data.blockCaption }}」</strong>
          <span class="muted small">
            {{ answers.data.assetName }} › {{ answers.data.sheetName }} · 第 {{ answers.data.blockStart }}–{{ answers.data.blockEnd }} 行
            · {{ answeredCount }}/{{ answerItems.length }} 题落在这一张，黄底是题干、绿底是答案
          </span>
        </div>
        <div v-if="isAdmin" class="sheet-actions">
          <button class="btn" :disabled="answers.openingWps" @click="openAnswerBlockInWps">
            <span v-if="answers.openingWps" class="spinner"></span>
            <span v-else>用 WPS 打开这张小表</span>
          </button>
        </div>
      </section>

      <p v-if="!isAdmin && answers.data.blockNo" class="scope-note">
        你只能看到命中的这一张小表（第 {{ answers.data.blockStart }}–{{ answers.data.blockEnd }} 行），附件里的其它小表不会展示。
      </p>

      <p v-if="blockView.error" class="error">{{ blockView.error }}</p>

      <section v-if="answers.data.blockNo" class="block-view">
        <div v-if="blockView.loading" class="muted small">正在读取这张小表…</div>
        <div v-else-if="blockView.rows.length" class="table-wrap block-wrap">
          <table class="grid">
            <thead>
              <tr>
                <th class="w-row">行</th>
                <th v-for="(col, ci) in blockView.columns" :key="ci">{{ col || `第${ci + 1}列` }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in blockView.rows" :key="row.rowNo" :class="{ 'has-answer': rowMarks[row.rowNo] }">
                <td class="w-row">{{ row.rowNo }}</td>
                <td
                  v-for="(cell, ci) in row.cells"
                  :key="ci"
                  :class="{ 'cell-hit': (rowMarks[row.rowNo]?.hit || []).includes(ci), 'cell-ans': rowMarks[row.rowNo]?.answer === ci }"
                >
                  {{ cell }}
                  <span v-if="rowMarks[row.rowNo]?.answer === ci" class="ans-badge">
                    第 {{ (rowMarks[row.rowNo]?.nos || []).join('、') }} 题答案
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else-if="!blockView.loading" class="muted small">这张小表没有读到内容。</p>
      </section>

      <section class="answers-detail">
        <h4>每题答案（{{ answeredCount }}/{{ answerItems.length }} 题命中）</h4>
        <div class="table-wrap">
          <table class="grid">
            <thead>
              <tr>
                <th class="w-no">题号</th>
                <th>题干</th>
                <th>答案</th>
                <th class="w-block">小表</th>
                <th>位置</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in answerItems" :key="item.no" :class="{ 'miss-row': !item.found }">
                <td class="w-no">{{ item.no }}</td>
                <td>{{ item.question }}</td>
                <td>
                  <template v-if="item.found">
                    <strong>{{ item.answer }}</strong>
                    <span v-if="item.answerColumn" class="muted small">（{{ item.answerColumn }}）</span>
                  </template>
                  <span v-else class="muted small">没命中</span>
                </td>
                <td class="w-block">
                  <template v-if="item.found"><strong>表{{ item.blockNo }}</strong></template>
                  <span v-else class="muted small">—</span>
                </td>
                <td class="ellipsis" :title="answerSource(item)">{{ answerSource(item) || '换个更独特的题干片段再试' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>
  </section>

<section v-if="showText" class="panel tpl-card">
    <div class="card-head">
      <h2>整段模板粘贴</h2>
      <span class="muted small">「科目名称：xxx」定位表；「N题：yyy」按顺序检索，后一题只在上一题命中的表里搜</span>
      <button class="btn text" @click="fillDemo">填入演示模板</button>
      <button class="btn text" @click="showText = false">返回逐题匹配</button>
    </div>
    <textarea
      v-model="text"
      rows="9"
      spellcheck="false"
      :placeholder="PLACEHOLDER"
    ></textarea>
    <div class="actions">
      <button class="btn primary" :disabled="state.loading" @click="run">
        <span v-if="state.loading" class="spinner"></span>
        <span v-else>按模板检索</span>
      </button>
      <span class="muted small">灰色提示就是模板格式，直接从 Excel/微信复制过来粘进去即可</span>
    </div>
    <p v-if="state.error" class="error">{{ state.error }}</p>
  </section>

  <div class="toolbar" v-if="showText && state.data && rows.length">
    <button class="btn" :disabled="state.exporting" @click="exportImage">
      <span v-if="state.exporting" class="spinner"></span>
      <span v-else>导出长图（并复制）</span>
    </button>
    <span v-if="state.notice" class="notice-text">{{ state.notice }}</span>
  </div>

  <div v-if="showText && state.data" class="result">
    <div class="result-head">
      <h3>模板检索结果</h3>
    </div>

    <!-- 最终收窄到的那张小表 -->
    <section v-if="finalBlock && finalSheet" class="final-block">
      <div class="final-main">
        <strong>最终命中：小表 {{ finalBlock.no }}「{{ finalBlock.caption }}」</strong>
        <span class="muted small">
          {{ finalSheet.assetName }} › {{ finalSheet.sheetName }} · 第 {{ finalBlock.startRowNo }}–{{ finalBlock.endRowNo }} 行
          · {{ finalCovered }}/{{ questionCount }} 个关键词命中 · {{ rows.length }} 条命中明细
        </span>
      </div>
      <div class="sheet-actions">
        <button
          class="btn"
          :disabled="state.openingBlock === `${finalSheet.sheetId}-${finalBlock.no}`"
          @click="openFinalWps"
        >
          <span v-if="state.openingBlock === `${finalSheet.sheetId}-${finalBlock.no}`" class="spinner"></span>
          <span v-else>用 WPS 打开这张小表</span>
        </button>
        <button class="btn text" @click="openFinalViewer">网页查看这张小表</button>
      </div>
    </section>

    <p v-if="!isAdmin" class="scope-note">
      你只能看到命中的这一张小表（第 {{ finalBlock.startRowNo }}–{{ finalBlock.endRowNo }} 行），附件里的其它小表不会展示。
    </p>

    <!-- 表基本信息 + 小表格划分（仅管理者可见） -->
    <section v-if="isAdmin && sheets.length" class="sheet-briefs">
      <h4>命中的表（基本信息）</h4>
      <article v-for="sheet in sheets" :key="sheet.sheetId" class="sheet-card">
        <header>
          <strong>{{ sheet.assetName }}</strong>
          <span class="tag">{{ sheet.sheetName }}</span>
          <span class="muted small">
            第 {{ sheet.sheetIndex }} / {{ sheet.sheetCount }} 张 · {{ sheet.rowCount }} 行 · {{ sheet.colCount }} 列 ·
            {{ sheet.blockCount }} 个小表
          </span>
          <div class="sheet-actions">
            <button class="btn text" @click="toggleBlocks(sheet.sheetId)">
              {{ state.showBlocks === String(sheet.sheetId) ? '收起小表' : '查看小表' }}
            </button>
            <button class="btn text" @click="openSheetBrief(sheet)">打开该表</button>
            <button class="btn text" :disabled="state.openingSheet === String(sheet.sheetId)" @click="openSheetInWps(sheet)">
              <span v-if="state.openingSheet === String(sheet.sheetId)" class="spinner"></span>
              <span v-else>用 WPS 打开</span>
            </button>
            <button class="btn text" :disabled="state.exportingSheet === String(sheet.sheetId)" @click="downloadSheet(sheet)">
              <span v-if="state.exportingSheet === String(sheet.sheetId)" class="spinner"></span>
              <span v-else>导出该表</span>
            </button>
          </div>
        </header>
        <p class="cols muted small">列名：{{ sheet.columns.join(' / ') || '（无列名）' }}</p>
        <div v-if="state.showBlocks === String(sheet.sheetId)" class="blocks">
          <button
            v-for="block in sheet.blocks"
            :key="block.no"
            class="block-tag"
            :class="{ active: rowsOfSheet(sheet.sheetId).some((r) => r.blockNo === block.no) }"
            :disabled="state.openingBlock === `${sheet.sheetId}-${block.no}`"
            title="点击用 WPS 打开并定位到这张小表"
            @click="openBlockInWps(sheet, block)"
          >
            <span v-if="state.openingBlock === `${sheet.sheetId}-${block.no}`" class="spinner"></span>
            <span v-else>表{{ block.no }}「{{ block.caption }}」{{ block.startRowNo }}–{{ block.endRowNo }} 行</span>
          </button>
        </div>
      </article>
    </section>

    <!-- 单张汇总表 -->
    <section v-if="rows.length" class="summary">
      <h4>命中明细（{{ rows.length }} 行）</h4>
      <div class="table-wrap">
        <table class="grid">
          <thead>
            <tr>
              <th class="w-no">题号</th>
              <th class="w-kw">关键词</th>
              <th class="w-block">小表</th>
              <th>命中内容</th>
              <th class="w-op">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.rowId" class="hit-row" @click="openRow(row)">
              <td class="w-no">{{ row.no }}</td>
              <td class="w-kw"><span class="kw">{{ row.keyword }}</span></td>
              <td class="w-block">
                <template v-if="row.blockNo">
                  <strong>表{{ row.blockNo }}</strong>
                  <br />
                  <span class="muted small">{{ row.blockStart }}–{{ row.blockEnd }} 行</span>
                </template>
                <span v-else class="muted small">未识别</span>
              </td>
              <td class="ellipsis" :title="row.cells.join(' · ')">{{ summary(row.cells) }}</td>
              <td class="w-op">
                <button class="btn text" @click.stop="openRow(row)">打开定位</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <div v-if="!state.data.tables.length" class="panel empty">
      {{ isAdmin
        ? '没有按文件名 / 工作表名找到这个科目的表。请先在「表格库」上传文件名或工作表名里带科目名称的表格。'
        : '没有找到这个科目的表，或这个科目不在你的可查范围里，请联系管理者。' }}
    </div>
  </div>

  <SheetViewer
    v-if="viewer.open"
    :asset-id="viewer.assetId"
    :sheet-id="viewer.sheetId"
    :asset-name="viewer.assetName"
    :sheet-name="viewer.sheetName"
    :highlight-row-no="viewer.rowNo"
    :highlight-rows="viewer.rowNos"
    :hit-cells="viewer.hitCells"
    :keywords="viewer.keywords"
    :range-from="viewer.rangeFrom"
    :range-to="viewer.rangeTo"
    :block-label="viewer.blockLabel"
    :locked="!isAdmin"
    @close="viewer.open = false"
  />
</template>

<style scoped>
.tpl-card {
  padding: 18px 20px;
  margin-bottom: 14px;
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

.card-head .btn.text {
  margin-left: auto;
}

.small {
  font-size: 12px;
}

textarea {
  width: 100%;
  padding: 12px 14px;
  font-size: 13px;
  line-height: 1.7;
  font-family: "Consolas", "Microsoft YaHei", monospace;
  resize: vertical;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fff;
  color: var(--ink);
  outline: none;
}

textarea::placeholder {
  color: #b7bfcc;
  font-size: 12px;
  line-height: 1.7;
  opacity: 1;
}

textarea:focus {
  border-color: var(--brand);
}

textarea:focus::placeholder {
  color: #cfd6e0;
}

.actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
  flex-wrap: wrap;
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

.result-head {
  display: flex;
  align-items: baseline;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.result-head h3 {
  margin: 0;
  font-size: 15px;
}

.hint-line {
  margin: 0 0 10px;
  font-size: 12px;
  color: var(--warn);
}

.steps {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 14px;
  margin-bottom: 16px;
  background: #f8fafd;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.step {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  flex-wrap: wrap;
}

.step.miss .step-scope {
  color: var(--danger);
}

.step-no {
  display: inline-flex;
  width: 20px;
  height: 20px;
  align-items: center;
  justify-content: center;
  border-radius: 5px;
  background: var(--brand);
  color: #fff;
  font-size: 11px;
}

.step-kw {
  font-weight: 600;
}

.arrow {
  color: var(--ink-3);
}

.step-scope {
  color: var(--ink-2);
}

.final-block {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 16px;
  margin-bottom: 14px;
  border: 1px solid #f0c96a;
  border-left: 4px solid #f0a500;
  border-radius: 8px;
  background: linear-gradient(90deg, #fffaea, #fff);
}

.final-main {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.final-main strong {
  font-size: 14px;
  color: #8a5b00;
}

.sheet-briefs {
  margin-bottom: 18px;
}

.sheet-briefs h4,
.summary h4 {
  margin: 0 0 10px;
  font-size: 13px;
}

.sheet-card {
  padding: 12px 14px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fff;
  margin-bottom: 8px;
}

.sheet-card header {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.sheet-actions {
  margin-left: auto;
  display: flex;
  gap: 6px;
}

.cols {
  margin: 6px 0 0;
}

.blocks {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--line);
}

.block-tag {
  padding: 3px 8px;
  border-radius: 999px;
  border: 1px solid transparent;
  background: #f2f4f8;
  color: var(--ink-2);
  font-size: 12px;
  cursor: pointer;
  font-family: inherit;
}

.block-tag:hover {
  background: #e8eefb;
  border-color: #c7d7f5;
  color: var(--ink);
}

.block-tag:disabled {
  cursor: wait;
  opacity: 0.7;
}

.block-tag.active {
  background: #fff7cc;
  color: var(--ink);
  font-weight: 600;
}

.table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fff;
}

.grid {
  border-collapse: collapse;
  width: 100%;
  font-size: 12px;
}

.grid th,
.grid td {
  border-bottom: 1px solid var(--line);
  padding: 8px 10px;
  text-align: left;
  vertical-align: top;
}

.grid thead th {
  background: #f7f9fc;
  font-weight: 600;
  white-space: nowrap;
}

.hit-row {
  cursor: pointer;
}

.hit-row:hover {
  background: #f6fbff;
}

.w-no { width: 52px }
.w-kw { width: 100px }
.w-block { width: 92px }
.w-col { width: 100px }
.w-op { width: 88px }
.w-row { width: 44px; color: #9aa4b2 }

/* 逐题匹配结果里的整张小表 */
.block-wrap {
  max-height: 420px;
  overflow: auto;
}

.block-wrap .grid td {
  white-space: normal;
  word-break: break-word;
  min-width: 96px;
}

.block-wrap .grid td.cell-hit {
  background: #fff6cc;
  font-weight: 600;
}

.block-wrap .grid td.cell-ans {
  background: #e6f7ec;
  font-weight: 700;
  color: #0f6b3f;
}

.ans-badge {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 8px;
  background: #0f6b3f;
  color: #fff;
  font-size: 10px;
  font-weight: 400;
  white-space: nowrap;
}

.block-view {
  margin-top: 10px;
}

.answers-detail {
  margin-top: 16px;
}

.answers-detail h4 {
  margin: 0 0 8px;
  font-size: 13px;
}

.miss-row td {
  background: #fdfafa;
  color: #8a919c;
}

.kw {
  color: var(--brand);
  font-weight: 600;
}

.ellipsis {
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ---- 逐题匹配 ---- */
.q-rows {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.q-row {
  display: flex;
  gap: 8px;
  align-items: center;
}

.q-input {
  flex: 1;
  min-width: 0;
  padding: 11px 12px;
  font-size: 13px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: #f7f8fa;
  outline: none;
}

.q-input:focus {
  border-color: var(--brand);
  background: #fff;
}

.q-actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.q-actions .btn {
  flex: 1;
}

.btn.add-row {
  background: #fff;
  border-color: #c7d7f5;
  color: var(--brand);
  padding: 9px;
}

.btn.add-row:hover {
  background: var(--brand-soft);
  border-color: var(--brand);
}

.btn.clear-all {
  background: #fff;
  border-color: var(--line);
  color: var(--danger);
  padding: 9px;
}

.btn.clear-all:hover {
  background: #fdf3f3;
  border-color: #f2c2c2;
}

.subject-row {
  margin-top: 14px;
}

.subject-row input {
  width: 100%;
  padding: 11px 12px;
  font-size: 13px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: #f7f8fa;
  outline: none;
}

.subject-row input:focus {
  border-color: var(--brand);
  background: #fff;
}

.btn.query-btn {
  width: 100%;
  margin-top: 10px;
  padding: 11px;
  font-size: 14px;
  background: #1e5cd6;
  border-color: #1e5cd6;
}

.btn.query-btn:hover {
  background: #1a4fbb;
  border-color: #1a4fbb;
}

.answer-result {
  margin-top: 16px;
}

.answer-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.answer-item {
  display: flex;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--line);
  border-left: 3px solid var(--brand);
  border-radius: 10px;
  background: #fff;
}

.answer-item.miss {
  border-left-color: var(--danger);
  background: #fdfafa;
}

.answer-no {
  flex: 0 0 auto;
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  background: var(--brand);
  color: #fff;
  font-size: 12px;
}

.answer-main {
  min-width: 0;
}

.answer-q {
  margin: 0 0 6px;
  font-size: 12px;
  color: var(--ink-2);
  overflow: hidden;
  text-overflow: ellipsis;
}

.answer-value {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--ink);
  line-height: 1.6;
}

.answer-src {
  margin: 6px 0 0;
}

@media (max-width: 720px) {
  .toolbar {
    gap: 8px;
  }

  .final-block {
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
    padding: 10px 12px;
  }

  .final-block .btn {
    width: 100%;
  }

  .q-row {
    align-items: stretch;
  }

  .q-input {
    font-size: 16px;
    padding: 10px 12px;
  }

  .steps {
    padding: 10px;
  }

  .step {
    font-size: 12px;
    line-height: 1.6;
  }

  .block-wrap {
    max-height: none;
  }

  .sheet-card {
    padding: 10px 12px;
  }

  .sheet-actions {
    margin-left: 0;
  }

  .answer-item {
    gap: 8px;
    padding: 10px 12px;
  }

  .answer-value {
    word-break: break-word;
  }
}
</style>
