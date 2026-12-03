<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, formatSize, formatTime } from '../api'

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const keyword = ref('')
const status = ref('')
const loading = ref(false)
const stats = ref(null)
const notice = reactive({ text: '', type: '' })
const fileInput = ref(null)
const busyId = ref(null)

const upload = reactive({ items: [], tags: '', busy: false, dragging: false, done: 0, total: 0 })
const uploadOpen = ref(false)

let uploadSeq = 0
const MAX_FILES = 20

const preview = reactive({
  open: false,
  loading: false,
  asset: null,
  sheets: [],
  active: null,
  rows: [],
  columns: [],
  total: 0,
  page: 1,
  size: 50
})

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / size)))
const previewPages = computed(() => Math.max(1, Math.ceil(preview.total / preview.size)))

// 工作表级学科授权：sheetId -> { ids:[], names:[] }，管理者可逐表调整
const sheetSubjects = reactive({ map: {}, library: [], loading: false })
const subjectEdit = reactive({ open: false, sheetId: null, sheetName: '', checked: [], keyword: '', busy: false })

const activeSheetSubjects = computed(() => {
  const entry = sheetSubjects.map[preview.active]
  return entry ? entry.names : []
})

const filteredSubjects = computed(() => {
  const kw = subjectEdit.keyword.trim().toLowerCase()
  const list = sheetSubjects.library
  return kw ? list.filter((item) => item.name.toLowerCase().includes(kw)) : list
})

async function loadSheetSubjects(assetId) {
  sheetSubjects.loading = true
  try {
    const rows = await api.sheetSubjects(assetId)
    const map = {}
    rows.forEach((row) => {
      map[row.sheetId] = { ids: row.subjectIds || [], names: Object.values(row.subjectNames || {}) }
    })
    sheetSubjects.map = map
  } catch (e) {
    sheetSubjects.map = {}
  } finally {
    sheetSubjects.loading = false
  }
}

async function loadSubjectLibrary() {
  if (sheetSubjects.library.length) return
  try {
    const data = await api.subjectsAdmin({ page: 1, size: 200 })
    const rows = data.rows || data.items || data.content || []
    sheetSubjects.library = rows.map((item) => ({ id: item.id, name: item.name }))
  } catch (e) {
    sheetSubjects.library = []
  }
}

function openSubjectEditor(sheet) {
  subjectEdit.open = true
  subjectEdit.sheetId = sheet.id
  subjectEdit.sheetName = sheet.name
  subjectEdit.keyword = ''
  subjectEdit.checked = [...(sheetSubjects.map[sheet.id]?.ids || [])]
  loadSubjectLibrary()
}

function toggleSubject(id) {
  const index = subjectEdit.checked.indexOf(id)
  if (index >= 0) {
    subjectEdit.checked.splice(index, 1)
  } else {
    subjectEdit.checked.push(id)
  }
}

async function saveSubjectEdit() {
  subjectEdit.busy = true
  try {
    await api.setSheetSubjects(preview.asset.id, subjectEdit.sheetId, subjectEdit.checked)
    await loadSheetSubjects(preview.asset.id)
    subjectEdit.open = false
    showNotice('工作表学科已更新', 'success')
  } catch (e) {
    showNotice(e.message, 'error')
  } finally {
    subjectEdit.busy = false
  }
}

const statusText = {
  READY: '已入库',
  PARSING: '解析中',
  FAILED: '解析失败',
  NEED_OCR: '待 OCR'
}

onMounted(() => {
  loadStats()
  loadList(1)
})

async function loadStats() {
  try {
    stats.value = await api.stats()
  } catch (e) {
    /* 统计失败不影响主流程 */
  }
}

async function loadList(p = 1) {
  loading.value = true
  try {
    const data = await api.listTables({ keyword: keyword.value.trim(), status: status.value, page: p, size })
    list.value = data.items
    total.value = data.total
    page.value = p
  } catch (e) {
    showNotice(e.message, 'error')
  } finally {
    loading.value = false
  }
}

function showNotice(text, type = 'info') {
  notice.text = text
  notice.type = type
  if (type === 'success') {
    setTimeout(() => {
      if (notice.type === 'success') notice.text = ''
    }, 4000)
  }
}

function addFiles(fileList) {
  const incoming = Array.from(fileList || [])
  for (const file of incoming) {
    if (upload.items.length >= MAX_FILES) {
      showNotice(`一次最多 ${MAX_FILES} 份，超出的文件没有加进来`, 'error')
      break
    }
    const exists = upload.items.some(
      (item) => item.file.name === file.name && item.file.size === file.size
    )
    if (exists) continue
    upload.items.push({ id: ++uploadSeq, file, state: 'pending', message: '' })
  }
  upload.total = upload.items.length
  upload.done = upload.items.filter((item) => item.state === 'ok' || item.state === 'duplicate').length
}

function onFileChange(event) {
  addFiles(event.target.files)
  if (fileInput.value) fileInput.value.value = ''
}

function onDrop(event) {
  upload.dragging = false
  addFiles(event.dataTransfer?.files)
}

function removePicked(id) {
  if (upload.busy) return
  upload.items = upload.items.filter((item) => item.id !== id)
  upload.total = upload.items.length
  upload.done = upload.items.filter((item) => item.state === 'ok' || item.state === 'duplicate').length
}

const stateLabels = {
  pending: '待上传',
  uploading: '解析中',
  ok: '已入库',
  duplicate: '已存在',
  failed: '失败'
}

function stateText(state) {
  return stateLabels[state] || state
}

function clearPicked() {
  if (upload.busy) return
  upload.items = []
  upload.total = 0
  upload.done = 0
}

/** 轮询异步导入任务：每 800ms 一次，最多等 20 分钟 */
async function pollUploadJob(jobId, onTick) {
  for (let i = 0; i < 1500; i++) {
    const job = await api.uploadJob(jobId)
    if (onTick) onTick(job)
    if (job.status !== 'RUNNING') return job
    await new Promise((resolve) => setTimeout(resolve, 800))
  }
  throw new Error('解析时间过长，请稍后到表格库查看结果（后台仍在继续）')
}

async function doUpload() {  const pending = upload.items.filter((item) => item.state !== 'ok' && item.state !== 'duplicate')
  if (!pending.length) {
    showNotice(upload.items.length ? '这些文件都已经上传过了' : '请先选择文件', 'error')
    return
  }
  upload.busy = true
  notice.text = ''
  upload.total = upload.items.length
  upload.done = 0
  let okCount = 0
  let dupCount = 0
  let failCount = 0
  try {
    // 逐个上传：进度能逐份回显，单份失败也不影响后面的文件
    for (const item of upload.items) {
      if (item.state === 'ok' || item.state === 'duplicate' || item.state === 'failed') {
        if (item.state === 'ok') okCount++
        if (item.state === 'duplicate') dupCount++
        if (item.state === 'failed') failCount++
        continue
      }
      item.state = 'uploading'
      item.message = '正在上传'
      try {
        const form = new FormData()
        form.append('files', item.file)
        if (upload.tags.trim()) form.append('tags', upload.tags.trim())
        form.append('uploader', 'admin')
        // 解析在后台跑，这里轮询任务进度：大表不再把请求挂到浏览器超时
        const job = await api.uploadAsync(form)
        item.message = job.phase || '解析中'
        const finished = await pollUploadJob(job.id, (current) => {
          item.message = `${current.phase || '解析中'}（${current.percent ?? 0}%）`
        })
        if (finished.status === 'FAILED') {
          throw new Error(finished.error || '解析任务中断')
        }
        const first = finished.items?.[0]
        if (first && !first.ok) {
          item.state = 'failed'
          item.message = first.message
          failCount++
        } else if (first?.duplicate) {
          item.state = 'duplicate'
          item.message = first.message
          dupCount++
        } else {
          item.state = 'ok'
          item.message = `解析完成：${first?.sheetCount ?? 0} 个工作表 / ${first?.rowCount ?? 0} 行`
          okCount++
        }
      } catch (e) {
        item.state = 'failed'
        item.message = e.message
        failCount++
      }
      upload.done = okCount + dupCount + failCount
    }
    const parts = []
    if (okCount) parts.push(`成功 ${okCount} 份`)
    if (dupCount) parts.push(`已存在 ${dupCount} 份`)
    if (failCount) parts.push(`失败 ${failCount} 份`)
    showNotice(`本批上传结束：${parts.join('，') || '没有文件'}`, failCount ? 'error' : 'success')
    await loadList(1)
    await loadStats()
  } finally {
    upload.busy = false
  }
}

async function removeAsset(item) {
  if (!window.confirm(`确定删除「${item.name}」及其全部索引吗？该操作不可恢复。`)) {
    return
  }
  busyId.value = item.id
  try {
    await api.remove(item.id)
    showNotice('已删除', 'success')
    await loadList(page.value)
    await loadStats()
  } catch (e) {
    showNotice(e.message, 'error')
  } finally {
    busyId.value = null
  }
}

async function reparse(item) {
  busyId.value = item.id
  try {
    const result = await api.reparse(item.id)
    showNotice(`重新解析完成：${result.sheetCount} 表 / ${result.rowCount} 行`, 'success')
    await loadList(page.value)
    await loadStats()
  } catch (e) {
    showNotice(e.message, 'error')
    await loadList(page.value)
  } finally {
    busyId.value = null
  }
}

async function openPreview(item) {
  preview.open = true
  preview.loading = true
  preview.asset = item
  preview.sheets = []
  preview.rows = []
  preview.columns = []
  preview.total = 0
  try {
    const detail = await api.detail(item.id)
    preview.sheets = detail.sheets
    await loadSheetSubjects(item.id)
    if (detail.sheets.length) {
      preview.active = detail.sheets[0].id
      await loadPreviewRows(1)
    }
  } catch (e) {
    showNotice(e.message, 'error')
  } finally {
    preview.loading = false
  }
}

async function loadPreviewRows(p = 1) {
  if (!preview.active) return
  preview.loading = true
  try {
    const data = await api.rows(preview.asset.id, preview.active, { page: p, size: preview.size })
    preview.rows = data.rows
    preview.columns = data.columns
    preview.total = data.total
    preview.page = p
  } catch (e) {
    showNotice(e.message, 'error')
  } finally {
    preview.loading = false
  }
}

function switchSheet(sheetId) {
  preview.active = sheetId
  loadPreviewRows(1)
}


</script>

<template>
  <section class="stats">
    <div class="stat panel">
      <span class="label">表格文件</span>
      <strong>{{ stats?.assets ?? '-' }}</strong>
    </div>
    <div class="stat panel">
      <span class="label">已入库</span>
      <strong>{{ stats?.readyAssets ?? '-' }}</strong>
    </div>
    <div class="stat panel">
      <span class="label">工作表</span>
      <strong>{{ stats?.sheets ?? '-' }}</strong>
    </div>
    <div class="stat panel">
      <span class="label">索引行数</span>
      <strong>{{ stats?.rows ?? '-' }}</strong>
    </div>
    <div class="stat panel">
      <span class="label">检索次数</span>
      <strong>{{ stats?.searches ?? '-' }}</strong>
    </div>
  </section>

  <section class="panel list-card">
    <div class="card-head">
      <h2>表格库</h2>
      <div class="toolbar">
        <input v-model="keyword" type="text" placeholder="按文件名 / 标签搜索" @keyup.enter="loadList(1)" />
        <select v-model="status" @change="loadList(1)">
          <option value="">全部状态</option>
          <option value="READY">已入库</option>
          <option value="FAILED">解析失败</option>
          <option value="NEED_OCR">待 OCR</option>
        </select>
        <button class="btn" @click="loadList(1)">查询</button>
        <button class="btn primary" @click="uploadOpen = !uploadOpen">
          {{ uploadOpen ? '收起上传' : '上传新表格' }}
        </button>
      </div>
    </div>

    <div v-if="uploadOpen" class="upload-panel">
      <div
        class="dropzone"
        :class="{ dragging: upload.dragging }"
        @click="fileInput?.click()"
        @dragover.prevent="upload.dragging = true"
        @dragleave.prevent="upload.dragging = false"
        @drop.prevent="onDrop"
      >
        <input
          ref="fileInput"
          class="hidden-input"
          type="file"
          multiple
          accept=".xlsx,.xls,.xlsm,.csv,.tsv,.docx,.pdf,.png,.jpg,.jpeg,.bmp,.tif,.tiff,.webp"
          @change="onFileChange"
        />
        <div v-if="upload.items.length" class="picked">
          <div class="picked-head">
            <strong>已选 {{ upload.items.length }} 份</strong>
            <span v-if="upload.busy" class="muted">正在上传 {{ upload.done }} / {{ upload.total }}</span>
            <button class="btn text" :disabled="upload.busy" @click.stop="clearPicked">清空</button>
          </div>
          <ul class="picked-list">
            <li v-for="item in upload.items" :key="item.id" class="picked-row">
              <span class="picked-name" :title="item.file.name">{{ item.file.name }}</span>
              <span class="muted size">{{ formatSize(item.file.size) }}</span>
              <span class="file-state" :class="item.state">{{ stateText(item.state) }}</span>
              <button
                v-if="!upload.busy"
                class="btn text danger"
                @click.stop="removePicked(item.id)"
              >
                移除
              </button>
            </li>
          </ul>
          <div class="picked-more">
            <span class="muted small">继续拖入或点击空白处可以再加文件（一次最多 {{ MAX_FILES }} 份）</span>
          </div>
        </div>
        <div v-else class="placeholder">
          <div class="big">＋</div>
          <p>把文件拖到这里，或点击选择（可一次多选）</p>
          <p class="muted">Excel / CSV / Word(docx) / PDF / 图片（图片需先配置 OCR 服务）</p>
        </div>
      </div>

      <div class="upload-actions">
        <input v-model="upload.tags" type="text" placeholder="标签，例如：2023,销售,华东（可选）" />
        <button class="btn primary" :disabled="upload.busy || !upload.items.length" @click="doUpload">
          <span v-if="upload.busy" class="spinner"></span>
          <span v-else>{{ upload.items.length ? `上传并解析（${upload.items.length} 份）` : '上传并解析' }}</span>
        </button>
      </div>
    </div>

    <p v-if="notice.text" class="notice" :class="notice.type">{{ notice.text }}</p>

    <div class="table-wrap">
      <table class="grid">
        <thead>
          <tr>
            <th>文件名</th>
            <th>类型</th>
            <th>状态</th>
            <th>工作表</th>
            <th>行数</th>
            <th>大小</th>
            <th>上传时间</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="item in list" :key="item.id">
            <td :title="item.name" class="name-cell">{{ item.name }}</td>
            <td>{{ item.ext }}</td>
            <td>
              <span class="status" :class="item.status">{{ statusText[item.status] || item.status }}</span>
            </td>
            <td>{{ item.sheetCount }}</td>
            <td>{{ item.rowCount }}</td>
            <td>{{ formatSize(item.fileSize) }}</td>
            <td>{{ formatTime(item.createdAt) }}</td>
            <td class="ops">
              <button class="btn text" @click="openPreview(item)">预览</button>
              <button class="btn text" :disabled="busyId === item.id" @click="reparse(item)">重新解析</button>
              <button class="btn text danger" :disabled="busyId === item.id" @click="removeAsset(item)">删除</button>
            </td>
          </tr>
          <tr v-if="!list.length">
            <td colspan="8" class="empty-row">{{ loading ? '加载中…' : '还没有表格，先上传一份吧' }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="pager">
      <button class="btn" :disabled="page <= 1" @click="loadList(page - 1)">上一页</button>
      <span class="muted">{{ page }} / {{ totalPages }}（共 {{ total }} 份）</span>
      <button class="btn" :disabled="page >= totalPages" @click="loadList(page + 1)">下一页</button>
    </div>
  </section>

  <div v-if="preview.open" class="dialog-mask" @click.self="preview.open = false">
    <div class="dialog">
      <div class="dialog-head">
        <h3>{{ preview.asset?.name }}</h3>
        <span class="muted">共 {{ preview.total }} 行</span>
        <button class="btn text close" @click="preview.open = false">关闭</button>
      </div>
      <div class="dialog-body">
        <div class="sheet-tabs">
          <button
            v-for="sheet in preview.sheets"
            :key="sheet.id"
            class="chip"
            :class="{ active: sheet.id === preview.active }"
            @click="switchSheet(sheet.id)"
          >
            {{ sheet.name }}
            <span class="muted">（{{ sheet.rowCount }} 行）</span>
          </button>
        </div>
        <div class="sheet-subject-bar">
          <span class="muted">本表学科：</span>
          <template v-if="activeSheetSubjects.length">
            <span v-for="name in activeSheetSubjects" :key="name" class="subject-tag">{{ name }}</span>
          </template>
          <span v-else class="muted">未授权（仅管理者可见）</span>
          <button
            v-if="preview.active"
            class="btn text"
            type="button"
            @click="openSubjectEditor(preview.sheets.find((s) => s.id === preview.active))"
          >
            设置学科
          </button>
        </div>
        <div v-if="preview.loading" class="empty">加载中…</div>
        <div v-else class="table-wrap preview-table">
          <table class="grid">
            <thead>
              <tr>
                <th class="no">#</th>
                <th v-for="(column, i) in preview.columns" :key="i">{{ column }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, idx) in preview.rows" :key="idx" :class="{ 'header-row': row.header }">
                <td class="no">{{ row.rowNo }}</td>
                <td v-for="(cell, i) in row.cells" :key="i">{{ cell }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
      <div class="dialog-foot">
        <button class="btn" :disabled="preview.page <= 1" @click="loadPreviewRows(preview.page - 1)">上一页</button>
        <span class="muted">{{ preview.page }} / {{ previewPages }}</span>
        <button class="btn" :disabled="preview.page >= previewPages" @click="loadPreviewRows(preview.page + 1)">
          下一页
        </button>
      </div>
    </div>
  </div>

  <div v-if="subjectEdit.open" class="dialog-mask" @click.self="subjectEdit.open = false">
    <div class="dialog subject-dialog">
      <div class="dialog-head">
        <h3>设置学科：{{ subjectEdit.sheetName }}</h3>
        <span class="muted">已选 {{ subjectEdit.checked.length }} 个</span>
        <button class="btn text close" @click="subjectEdit.open = false">关闭</button>
      </div>
      <div class="dialog-body">
        <p class="tip">只有勾选学科的学生能检索、查看这张工作表；一个都不勾 = 收回所有使用者权限。</p>
        <input v-model="subjectEdit.keyword" type="text" placeholder="搜索科目名称" />
        <div class="subject-options">
          <label v-for="item in filteredSubjects" :key="item.id" class="subject-option">
            <input
              type="checkbox"
              :checked="subjectEdit.checked.includes(item.id)"
              @change="toggleSubject(item.id)"
            />
            <span>{{ item.name }}</span>
          </label>
          <div v-if="!filteredSubjects.length" class="empty">科目库里没有匹配的科目</div>
        </div>
      </div>
      <div class="dialog-foot">
        <button class="btn" @click="subjectEdit.open = false">取消</button>
        <button class="btn primary" :disabled="subjectEdit.busy" @click="saveSubjectEdit">
          {{ subjectEdit.busy ? '保存中…' : '保存' }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.stats {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 12px;
  margin-bottom: 18px;
}

.stat {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.stat .label {
  font-size: 12px;
  color: var(--ink-2);
}

.stat strong {
  font-size: 20px;
}

.list-card {
  padding: 18px 20px;
  margin-bottom: 18px;
}

/* 上传新表格收进「表格库」卡片里：按钮展开，默认收起，页面先看列表 */
.upload-panel {
  padding: 14px;
  margin-bottom: 14px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fafbfd;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.card-head h2 {
  margin: 0;
  font-size: 15px;
}

.token-row {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.token-row input {
  flex: 1;
  max-width: 320px;
}

.dropzone {
  border: 1.5px dashed #ccd5e3;
  border-radius: 12px;
  padding: 26px;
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
  font-size: 26px;
  color: var(--brand);
  line-height: 1;
  margin-bottom: 8px;
}

.placeholder p {
  margin: 4px 0;
  font-size: 13px;
}

.picked {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 14px;
  text-align: left;
}

.picked-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.picked-head .btn {
  margin-left: auto;
}

.picked-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 220px;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.picked-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: #fff;
}

.picked-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}

.picked-row .size {
  font-size: 12px;
  white-space: nowrap;
}

.file-state {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 12px;
  background: #eef1f6;
  color: var(--ink-2);
  white-space: nowrap;
}

.file-state.ok {
  background: #e8f7ee;
  color: var(--ok);
}

.file-state.duplicate {
  background: #fff7e6;
  color: #b45309;
}

.file-state.failed {
  background: #fdecec;
  color: var(--danger);
}

.file-state.uploading {
  background: var(--brand-soft);
  color: var(--brand);
}

.picked-more {
  padding-top: 2px;
}

.upload-actions {
  display: flex;
  gap: 10px;
  margin-top: 12px;
}

.upload-actions input {
  flex: 1;
}

.notice {
  margin: 12px 0 0;
  font-size: 13px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #f2f4f8;
  color: var(--ink-2);
}

.notice.success {
  background: #e8f7ee;
  color: var(--ok);
}

.notice.error {
  background: #fdecec;
  color: var(--danger);
}

.toolbar {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.toolbar input {
  min-width: 200px;
}

.table-wrap {
  max-height: 520px;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.grid th,
.grid td {
  white-space: nowrap;
}

.name-cell {
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.ops {
  display: flex;
  gap: 2px;
}

.empty-row {
  text-align: center;
  color: var(--ink-2);
  padding: 28px;
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding-top: 14px;
}

.dialog-head .close {
  margin-left: auto;
}

.sheet-tabs {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.chip {
  border: 1px solid var(--line);
  background: #fafbfc;
  padding: 5px 12px;
  border-radius: 999px;
  cursor: pointer;
  font-size: 12px;
  color: var(--ink-2);
}

.chip.active {
  border-color: var(--brand);
  color: var(--brand);
  background: var(--brand-soft);
}

.preview-table {
  max-height: 56vh;
}

.header-row td {
  background: #f7f9ff;
  font-weight: 600;
}

@media (max-width: 720px) {
  .card-head {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
  }

  .upload-actions {
    flex-wrap: wrap;
  }

  .upload-actions input {
    flex: 1 1 100%;
    min-width: 0;
    width: 100%;
  }

  .upload-actions .btn {
    width: 100%;
  }

  .stats {
    grid-template-columns: repeat(2, 1fr);
    gap: 8px;
    margin-bottom: 12px;
  }

  .stat {
    padding: 10px 12px;
    gap: 2px;
  }

  .stat strong {
    font-size: 17px;
  }

  .list-card {
    padding: 14px;
    margin-bottom: 12px;
  }

  .upload-panel {
    padding: 10px;
  }

  .token-row {
    flex-wrap: wrap;
  }

  .token-row input {
    flex: 1 1 100%;
    max-width: none;
  }

  .toolbar {
    flex-direction: column;
    align-items: stretch;
  }

  .toolbar input,
  .toolbar select {
    min-width: 0;
    width: 100%;
  }

  .table-wrap {
    max-height: none;
  }

  .name-cell {
    max-width: 180px;
  }
}

.sheet-subject-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding: 8px 2px;
  font-size: 12px;
}

.sheet-subject-bar .btn.text {
  margin-left: auto;
  padding: 2px 6px;
  font-size: 12px;
}

.subject-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  background: #eef3ff;
  color: #2f5bd7;
  font-size: 12px;
}

.subject-dialog {
  max-width: 520px;
}

.subject-options {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 10px;
  max-height: 46vh;
  overflow: auto;
  padding: 6px 2px;
}

.subject-option {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 13px;
  padding: 3px 6px;
  border-radius: 6px;
}

.subject-option:hover {
  background: #f4f6fa;
}

.tip {
  margin: 0 0 8px;
  font-size: 12px;
  color: var(--ink-2);
}
</style>
