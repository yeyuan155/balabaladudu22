<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, downloadRosterTemplate, formatTime } from '../api'

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const keyword = ref('')
const subjectFilter = ref('')
const subjectOptions = ref([])
const librarySubjects = ref([])
const loading = ref(false)
const notice = reactive({ text: '', type: '' })
const busyId = ref(null)
const importInput = ref(null)
const importing = ref(false)

/** 刚生成的激活码：明文只在这里显示一次，关掉就没了 */
const codes = ref([])
const issuing = ref(false)

const form = reactive({
  open: false,
  id: null,
  name: '',
  studentNo: '',
  org: '',
  subjectText: '',
  busy: false
})

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / size)))

const pickedSubjects = computed(() => new Set(parseSubjects(form.subjectText)))
const allSubjectsPicked = computed(
  () => librarySubjects.value.length > 0 && librarySubjects.value.every((name) => pickedSubjects.value.has(name))
)

/** 科目一栏「全选」：一次填满科目库的全部科目，再点一次清空 */
function toggleAllSubjects() {
  if (!librarySubjects.value.length) {
    notice.text = '科目库还没有科目，请先到「科目库」添加或导入'
    notice.type = 'error'
    return
  }
  form.subjectText = allSubjectsPicked.value ? '' : librarySubjects.value.join('，')
}

onMounted(() => {
  load(1)
  loadSubjectOptions()
  loadLibrarySubjects()
})

async function loadSubjectOptions() {
  try {
    const data = await api.rosterSubjects()
    subjectOptions.value = data.rows || []
  } catch (e) {
    subjectOptions.value = []
  }
}

async function loadLibrarySubjects() {
  try {
    const data = await api.subjectsAdmin({ page: 1, size: 200 })
    librarySubjects.value = (data.rows || []).map((item) => item.name)
  } catch (e) {
    librarySubjects.value = []
  }
}

async function load(p = 1) {
  loading.value = true
  try {
    const data = await api.roster({
      page: p,
      size,
      keyword: keyword.value.trim(),
      subject: subjectFilter.value
    })
    rows.value = data.rows
    total.value = data.total
    page.value = p
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    loading.value = false
  }
}

function parseSubjects(raw) {
  if (!raw) return []
  return String(raw)
    .split(/[,，、;；|]/)
    .map((item) => item.trim())
    .filter(Boolean)
}

function openForm(item) {
  form.open = true
  form.id = item ? item.id : null
  form.name = item?.name || ''
  form.studentNo = item?.studentNo || ''
  form.org = item?.org || ''
  form.subjectText = parseSubjects(item?.subjects).join('，')
}

async function submit() {
  if (!form.name.trim() || !form.studentNo.trim()) {
    notice.text = '姓名和学号都要填'
    notice.type = 'error'
    return
  }
  form.busy = true
  try {
    const body = {
      name: form.name.trim(),
      studentNo: form.studentNo.trim(),
      org: form.org.trim(),
      subjects: form.subjectText.replace(/[，、;；|]/g, ',').replace(/,+/g, ',').replace(/^,|,$/g, '')
    }
    if (form.id) await api.updateRoster(form.id, body)
    else await api.addRoster(body)
    notice.text = form.id ? '已保存' : '已添加'
    notice.type = 'success'
    form.open = false
    await load(page.value)
    await loadSubjectOptions()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    form.busy = false
  }
}

async function remove(item) {
  if (!window.confirm(`确定从信息库里删除「${item.name} / ${item.studentNo}」？`)) return
  busyId.value = item.id
  try {
    await api.removeRoster(item.id)
    notice.text = '已删除'
    notice.type = 'success'
    await load(page.value)
    await loadSubjectOptions()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyId.value = null
  }
}

function pickImport() {
  importInput.value?.click()
}

function saveBlob(blob, fileName) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

async function onImport(event) {
  const file = event.target.files?.[0]
  if (!file) return
  importing.value = true
  notice.text = ''
  try {
    const payload = new FormData()
    payload.append('file', file)
    const result = await api.importRoster(payload)
    notice.text = `导入完成：新增 ${result.created} 条，刷新 ${result.updated || 0} 条，跳过（重复或没变化）${
      result.skipped
    } 条${result.errors?.length ? `；${result.errors.slice(0, 3).join('；')}` : ''}`
    notice.type = 'success'
    await load(1)
    await loadSubjectOptions()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    importing.value = false
    if (importInput.value) importInput.value.value = ''
  }
}

async function downloadTemplate() {
  try {
    const { blob, fileName } = await downloadRosterTemplate()
    saveBlob(blob, fileName)
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  }
}

/** 给某个人发一个新的激活码（会清掉他旧密码） */
async function issueActivation(item) {
  if (!window.confirm(`给 ${item.name}（${item.studentNo}）发新激活码？\n旧密码会立即失效，需要用新码重新设置。`)) return
  issuing.value = true
  try {
    const data = await api.rosterActivation(item.id)
    codes.value = [data]
    notice.text = ''
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    issuing.value = false
  }
}

/** 给所有还没设置密码的人批量发激活码 */
async function issueActivationBatch() {
  if (!window.confirm('给所有还没激活的学生批量生成激活码？\n生成后请马上导出保存，页面关掉就看不到明文了。')) return
  issuing.value = true
  try {
    const list = await api.rosterActivationBatch()
    codes.value = list || []
    if (!codes.value.length) {
      notice.text = '没有待激活的学生（所有人都已设置密码）'
      notice.type = ''
    } else {
      notice.text = ''
    }
    await load(page.value)
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    issuing.value = false
  }
}

/** 把激活码导成 CSV（Excel 直接能开） */
function downloadCodes() {
  const lines = ['学号,姓名,激活码,有效期至']
  for (const c of codes.value) {
    const expire = c.expiresAt ? String(c.expiresAt).replace('T', ' ').slice(0, 16) : ''
    lines.push(`"${c.studentNo}","${c.name}","${c.code}","${expire}"`)
  }
  // 加 BOM，Excel 打开中文不乱码
  const blob = new Blob(['\ufeff' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = '学生激活码.csv'
  a.click()
  URL.revokeObjectURL(url)
}
</script>

<template>
  <section class="panel list-card">
    <div class="card-head">
      <h2>信息库</h2>
      <div class="toolbar">
        <input v-model="keyword" type="text" placeholder="按姓名 / 学号搜索" @keyup.enter="load(1)" />
        <select v-model="subjectFilter" class="subject-filter" @change="load(1)">
          <option value="">全部科目</option>
          <option v-for="item in subjectOptions" :key="item" :value="item">{{ item }}</option>
        </select>
        <button class="btn" @click="load(1)">搜索</button>
        <button class="btn primary" @click="openForm(null)">新增</button>
        <button class="btn" :disabled="importing" @click="pickImport">
          <span v-if="importing" class="spinner"></span>
          <span v-else>一键上传信息库</span>
        </button>
        <button class="btn text" @click="downloadTemplate">下载模板</button>
        <button class="btn" :disabled="issuing" title="给所有还没有密码的学生生成一次性激活码" @click="issueActivationBatch">
          <span v-if="issuing" class="spinner"></span>
          <span v-else>批量发激活码</span>
        </button>
        <input ref="importInput" class="hidden-input" type="file" accept=".xlsx,.xls" @change="onImport" />
      </div>
    </div>

    <div v-if="codes.length" class="codes-panel">
      <div class="codes-head">
        <strong>激活码（只显示这一次）</strong>
        <div>
          <button class="btn text" @click="downloadCodes">导出 CSV</button>
          <button class="btn text" @click="codes = []">关闭</button>
        </div>
      </div>
      <p class="codes-tip">把对应学号的激活码单独发给本人，让他登录页点「用激活码设置密码」；逾期需重新生成。</p>
      <div class="codes-list">
        <span v-for="c in codes" :key="c.studentNo + c.code" class="code-chip">
          {{ c.name }} · {{ c.studentNo }} · <b>{{ c.code }}</b>
        </span>
      </div>
    </div>

    <div v-if="form.open" class="inline-form">
      <input v-model="form.name" type="text" placeholder="姓名" />
      <input v-model="form.studentNo" type="text" placeholder="学号（登录账号）" />
      <input v-model="form.org" type="text" placeholder="所属机构（可选）" />
      <div class="subject-field">
        <input
          v-model="form.subjectText"
          class="subject-input"
          type="text"
          list="roster-subject-options"
          placeholder="学科（多个用逗号分隔，如：西方经济学，管理学）"
        />
        <button
          class="btn text subject-all"
          type="button"
          :title="allSubjectsPicked ? '清空已选科目' : `填入科目库全部 ${librarySubjects.length} 个科目`"
          @click="toggleAllSubjects"
        >
          {{ allSubjectsPicked ? '取消全选' : '全选' }}
        </button>
        <datalist id="roster-subject-options">
          <option v-for="name in librarySubjects" :key="name" :value="name" />
        </datalist>
      </div>
      <button class="btn primary" :disabled="form.busy" @click="submit">保存</button>
      <button class="btn text" @click="form.open = false">取消</button>
    </div>

    <p v-if="notice.text" class="notice" :class="notice.type">{{ notice.text }}</p>

    <div class="table-wrap">
      <table class="grid">
      <thead>
        <tr>
          <th>#</th>
          <th>姓名</th>
          <th>学号</th>
          <th>所属机构</th>
          <th>学科</th>
          <th>登录</th>
          <th>更新时间</th>
          <th>操作</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(item, index) in rows" :key="item.id">
          <td class="rowno" data-label="#">{{ (page - 1) * size + index + 1 }}</td>
          <td data-label="姓名">{{ item.name }}</td>
          <td data-label="学号">{{ item.studentNo }}</td>
          <td data-label="机构">{{ item.org || '-' }}</td>
          <td data-label="学科">
            <span v-for="name in parseSubjects(item.subjects)" :key="name" class="subject-chip">{{ name }}</span>
            <span v-if="!parseSubjects(item.subjects).length" class="muted">-</span>
          </td>
          <td class="muted" data-label="登录">
            <span v-if="item.activated" class="state ok">已设密码</span>
            <span v-else class="state wait">待激活</span>
          </td>
          <td class="muted" data-label="更新时间">{{ formatTime(item.updatedAt || item.createdAt) }}</td>
          <td class="ops">
            <button class="btn text" :disabled="busyId === item.id || issuing" @click="issueActivation(item)">发激活码</button>
            <button class="btn text" :disabled="busyId === item.id" @click="openForm(item)">编辑</button>
            <button class="btn text danger" :disabled="busyId === item.id" @click="remove(item)">删除</button>
          </td>
        </tr>
        <tr v-if="!rows.length && !loading">
          <td colspan="8" class="muted empty-row">信息库还是空的，先「新增」或「一键上传信息库」</td>
        </tr>
      </tbody>
      </table>
    </div>

    <div class="pager">
      <button class="btn text" :disabled="page <= 1" @click="load(page - 1)">上一页</button>
      <span class="muted">第 {{ page }} / {{ totalPages }} 页，共 {{ total }} 条</span>
      <button class="btn text" :disabled="page >= totalPages" @click="load(page + 1)">下一页</button>
    </div>
  </section>
</template>

<style scoped>
.list-card {
  padding: 16px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.card-head h2 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.subject-filter {
  min-width: 96px;
  max-width: 140px;
  padding: 6px 8px;
  border: 1px solid #dcdfe6;
  border-radius: 8px;
  background: #fff;
  font-size: 13px;
}

.subject-field {
  display: flex;
  flex: 1 1 260px;
  gap: 6px;
  align-items: center;
  min-width: 0;
}

.subject-field .subject-input {
  flex: 1 1 auto;
  min-width: 0;
}

.subject-field .subject-all {
  flex: 0 0 auto;
  white-space: nowrap;
}

.roster-tip {
  margin: 8px 0 12px;
  font-size: 12px;
  line-height: 1.6;
}

.codes-panel {
  margin: 10px 0;
  padding: 10px 12px;
  border: 1px solid #ffd48a;
  background: #fffaf0;
  border-radius: 10px;
}

.codes-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.codes-tip {
  margin: 6px 0 8px;
  font-size: 12px;
  color: var(--ink-2);
  line-height: 1.6;
}

.codes-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.code-chip {
  font-size: 12px;
  padding: 3px 8px;
  border-radius: 6px;
  background: #fff;
  border: 1px dashed #e0b76a;
  font-family: ui-monospace, Menlo, Consolas, monospace;
}

.state {
  font-size: 12px;
  padding: 1px 6px;
  border-radius: 4px;
}

.state.ok {
  color: #1a7f4b;
  background: #e8f7ef;
}

.state.wait {
  color: #9a6b00;
  background: #fff4dd;
}

.table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.table-wrap .grid {
  border: 0;
  min-width: 720px;
}

.subject-chip {
  display: inline-block;
  margin: 0 4px 4px 0;
  padding: 2px 8px;
  border-radius: 999px;
  background: #eff4ff;
  color: #1d4ed8;
  font-size: 12px;
}

@media (max-width: 720px) {
  .card-head {
    flex-direction: column;
    align-items: stretch;
  }

  .toolbar {  display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 8px;
  }

  .toolbar input,
  .toolbar select {
    grid-column: 1 / -1;
    width: 100%;
    max-width: none;
    flex: 0 0 auto;
    padding: 10px 12px;
  }

  .toolbar .btn {
    width: 100%;
  }

  .inline-form input {
    flex: 1 1 100%;
    min-width: 0;
  }

  .subject-filter {
    flex: 1 1 120px;
  }

  .subject-field .subject-all {
    flex: 0 0 auto;
  }

  .subject-field {
    flex: 1 1 100%;
  }

  .table-wrap {
    border: 0;
  }

  /* 手机上把表格改成卡片列表：每行一张卡，字段名在左、值在右 */
  .table-wrap .grid,
  .table-wrap .grid tbody,
  .table-wrap .grid tr,
  .table-wrap .grid td {
    display: block;
    width: 100%;
    min-width: 0;
    max-width: none;
  }

  .table-wrap .grid thead {
    display: none;
  }

  .table-wrap .grid tr {
    border: 1px solid var(--line);
    border-radius: 10px;
    padding: 8px 12px;
    margin-bottom: 8px;
    background: #fff;
  }

  .table-wrap .grid tr:last-child {
    margin-bottom: 0;
  }

  .table-wrap .grid td {
    display: flex;
    justify-content: space-between;
    align-items: baseline;
    gap: 12px;
    border: 0;
    padding: 3px 0;
    text-align: right;
    word-break: break-word;
  }

  .table-wrap .grid td::before {
    content: attr(data-label);
    flex: none;
    color: var(--ink-2);
    font-size: 12px;
    text-align: left;
  }

  .table-wrap .grid td.rowno {
    color: var(--ink-3);
    font-size: 12px;
  }

  /* 卡片里省掉序号和更新时间，只留真正要看的字段 */
  .table-wrap .grid td.rowno,
  .table-wrap .grid td[data-label="更新时间"] {
    display: none;
  }

  .table-wrap .grid td.ops {
    justify-content: flex-end;
    padding-top: 6px;
    border-top: 1px dashed var(--line);
    margin-top: 6px;
  }

  .table-wrap .grid td.ops::before,
  .table-wrap .grid td.empty-row::before {
    content: none;
  }

  .table-wrap .grid td.empty-row {
    display: block;
    text-align: center;
    padding: 16px 0;
  }
}
</style>
