<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, downloadRosterTemplate, formatTime, getCurrentUser, isSuper } from '../api'

const me = getCurrentUser()
const superUser = isSuper()
const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const keyword = ref('')
const roleFilter = ref('')
const subjectFilter = ref('')
const subjectOptions = ref([])
const librarySubjects = ref([])
const loading = ref(false)
const notice = reactive({ text: '', type: '' })
const busyKey = ref(null)
const batchBusy = ref(false)
const selected = ref([])
const importInput = ref(null)
const importing = ref(false)

const form = reactive({
  open: false,
  editing: false,
  key: '',
  userId: null,
  name: '',
  studentNo: '',
  org: '',
  subjectText: '',
  role: 'USER',
  password: '',
  busy: false
})

const roleText = { ADMIN: '管理者', USER: '使用者', SUPER: '超级管理员' }
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / size)))
const pickedSubjects = computed(() => new Set(parseSubjects(form.subjectText)))
const allSubjectsPicked = computed(
  () => librarySubjects.value.length > 0 && librarySubjects.value.every((name) => pickedSubjects.value.has(name))
)
const pageSelectable = computed(() => rows.value.filter(canSelect))
const allSelected = computed(
  () => pageSelectable.value.length > 0 && pageSelectable.value.every((row) => selected.value.includes(row.key))
)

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
    const data = await api.subjectsAdmin({ page: 1, size: 500 })
    librarySubjects.value = (data.rows || []).map((item) => item.name)
  } catch (e) {
    librarySubjects.value = []
  }
}

async function load(p = 1) {
  loading.value = true
  try {
    const data = await api.people({
      page: p,
      size,
      keyword: keyword.value.trim(),
      role: roleFilter.value,
      subject: subjectFilter.value
    })
    rows.value = data.rows || []
    total.value = data.total || 0
    page.value = data.page || p
    const alive = new Set(pageSelectable.value.map((row) => row.key))
    selected.value = selected.value.filter((key) => alive.has(key))
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    loading.value = false
  }
}

function parseSubjects(raw) {
  if (!raw) return []
  if (Array.isArray(raw)) return raw.filter(Boolean)
  return String(raw)
    .split(/[,，、;；|]/)
    .map((item) => item.trim())
    .filter(Boolean)
}

function isSelf(row) {
  return !!me?.username && row.username === me.username
}

function canSelect(row) {
  if (isSelf(row)) return false
  return superUser || row.role !== 'ADMIN'
}

function toggleSelect(row) {
  if (!canSelect(row)) return
  const list = selected.value.slice()
  const index = list.indexOf(row.key)
  if (index >= 0) list.splice(index, 1)
  else list.push(row.key)
  selected.value = list
}

function toggleSelectAll() {
  selected.value = allSelected.value ? [] : pageSelectable.value.map((row) => row.key)
}

function statusOf(row) {
  if (!row.enabled) return { text: '已停用', cls: 'off' }
  if (!row.hasAccount) return { text: '未登录', cls: 'idle' }
  return { text: '正常', cls: 'on' }
}

function toggleAllSubjects() {
  if (!librarySubjects.value.length) {
    notice.text = '科目库还没有科目，请先到「科目库」添加或导入'
    notice.type = 'error'
    return
  }
  form.subjectText = allSubjectsPicked.value ? '' : librarySubjects.value.join('，')
}

function openForm(row) {
  form.open = true
  form.editing = !!row
  form.key = row?.key || ''
  form.userId = row?.userId || null
  form.name = row?.name || ''
  form.studentNo = row?.username || ''
  form.org = row?.org || ''
  form.subjectText = parseSubjects(row?.subjects).join('，')
  form.role = row?.role === 'ADMIN' ? 'ADMIN' : 'USER'
  form.password = ''
  form.busy = false
}

async function submit() {
  if (!form.name.trim()) {
    notice.text = '姓名要填'
    notice.type = 'error'
    return
  }
  if (!form.editing && !form.studentNo.trim()) {
    notice.text = '学号（登录账号）要填'
    notice.type = 'error'
    return
  }
  if (!form.editing && form.role === 'ADMIN' && !form.password) {
    notice.text = '管理者账号要设置密码'
    notice.type = 'error'
    return
  }
  form.busy = true
  try {
    const subjects = form.subjectText.replace(/[，、;；|]/g, ',').replace(/,+/g, ',').replace(/^,|,$/g, '')
    if (form.editing) {
      await api.updatePerson(form.key, { name: form.name.trim(), org: form.org.trim(), subjects })
      notice.text = '已保存'
    } else {
      const result = await api.addPerson({
        name: form.name.trim(),
        studentNo: form.studentNo.trim(),
        org: form.org.trim(),
        subjects,
        role: form.role,
        password: form.password
      })
      notice.text = result.message || '已添加'
    }
    notice.type = 'success'
    form.open = false
    await load(form.editing ? page.value : 1)
    await loadSubjectOptions()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    form.busy = false
  }
}

async function toggleEnabled(row) {
  const action = row.enabled ? 'disable' : 'enable'
  if (action === 'disable' && !row.hasAccount) {
    if (!window.confirm(`「${row.name || row.key}」还没登录过。停用后会先建一个停用账号，他尝试登录时会被拦住。继续？`)) {
      return
    }
  }
  busyKey.value = row.key
  try {
    const result = await api.batchPeople(action, [row.key])
    notice.text = result.message
    notice.type = result.skipped ? 'error' : 'success'
    await load(page.value)
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyKey.value = null
  }
}

async function resetPassword(row) {
  if (!row.userId) return
  const password = window.prompt(`给「${row.name || row.key}」设置新密码（8–32 位，字母+数字）`)
  if (password === null) return
  if (!password.trim()) {
    notice.text = '密码不能为空'
    notice.type = 'error'
    return
  }
  busyKey.value = row.key
  try {
    await api.updateUser(row.userId, { password: password.trim() })
    notice.text = '密码已重置'
    notice.type = 'success'
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyKey.value = null
  }
}

async function switchRole(row) {
  const target = row.role === 'ADMIN' ? 'USER' : 'ADMIN'
  const verb = target === 'ADMIN' ? '设为管理者（可管理表格库、人员与账号）' : '降为使用者（只能检索）'
  if (!window.confirm(`确定把「${row.name || row.key}」${verb}？`)) return
  busyKey.value = row.key
  try {
    await api.setPersonRole(row.key, target)
    notice.text = '角色已更新'
    notice.type = 'success'
    await load(page.value)
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyKey.value = null
  }
}

async function remove(row) {
  const tail = row.hasAccount ? '信息库登记与登录账号会一起删除' : '会删掉这条信息库登记'
  if (!window.confirm(`删除「${row.name || row.key} / ${row.key}」？\n${tail}，之后该学号要重新登记才能登录。`)) return
  busyKey.value = row.key
  try {
    await api.removePerson(row.key)
    notice.text = '已删除'
    notice.type = 'success'
    selected.value = selected.value.filter((key) => key !== row.key)
    await load(page.value)
    await loadSubjectOptions()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyKey.value = null
  }
}

async function runBatch(action) {
  if (!selected.value.length) return
  const count = selected.value.length
  const tips = {
    delete: `确定删除选中的 ${count} 人？\n信息库登记与登录账号会一起删除，之后这些学号要重新登记才能登录。`,
    disable: `确定停用选中的 ${count} 人？\n停用后不能登录，已登录的令牌也会失效。`,
    enable: `确定启用选中的 ${count} 人？`
  }
  if (!window.confirm(tips[action])) return
  batchBusy.value = true
  try {
    const result = await api.batchPeople(action, selected.value)
    notice.text = result.message
    notice.type = 'success'
    selected.value = []
    await load(page.value)
    await loadSubjectOptions()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    batchBusy.value = false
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
    notice.text = `导入完成：新增 ${result.created} 条，刷新 ${result.updated || 0} 条，跳过 ${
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
</script>

<template>
  <section class="panel list-card">
    <div class="card-head">
      <div class="title-line">
        <h2>信息库</h2>
        <span class="muted small">共 {{ total }} 人 · 信息库与登录账号合成一张表</span>
      </div>
      <div class="toolbar">
        <input v-model="keyword" type="text" placeholder="姓名 / 学号 / 机构" @keyup.enter="load(1)" />
        <select v-model="roleFilter" @change="load(1)">
          <option value="">全部角色</option>
          <option value="USER">使用者</option>
          <option value="ADMIN">管理者</option>
        </select>
        <select v-model="subjectFilter" class="subject-filter" @change="load(1)">
          <option value="">全部学科</option>
          <option v-for="item in subjectOptions" :key="item" :value="item">{{ item }}</option>
        </select>
        <button class="btn" @click="load(1)">搜索</button>
        <button class="btn primary" @click="openForm(null)">新增</button>
        <button class="btn" :disabled="importing" @click="pickImport">
          <span v-if="importing" class="spinner"></span>
          <span v-else>一键上传信息库</span>
        </button>
        <button class="btn text" @click="downloadTemplate">下载模板</button>
        <button class="btn text" :disabled="loading" @click="load(page)">刷新</button>
        <input ref="importInput" class="hidden-input" type="file" accept=".xlsx,.xls" @change="onImport" />
      </div>
    </div>

    <div v-if="form.open" class="inline-form">
      <div class="form-row">
        <input v-model="form.name" type="text" placeholder="姓名" />
        <input v-model="form.studentNo" type="text" :disabled="form.editing" placeholder="学号（登录账号）" />
      </div>
      <div class="form-row">
        <input v-model="form.org" type="text" placeholder="所属机构（可选）" />
        <select v-if="!form.editing && superUser" v-model="form.role">
          <option value="USER">使用者</option>
          <option value="ADMIN">管理者</option>
        </select>
        <input
          v-if="!form.editing && form.role === 'ADMIN'"
          v-model="form.password"
          type="password"
          placeholder="管理者登录密码"
        />
      </div>
      <div class="form-row">
        <div class="subject-field">
          <input
            v-model="form.subjectText"
            class="subject-input"
            type="text"
            list="people-subject-options"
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
          <datalist id="people-subject-options">
            <option v-for="name in librarySubjects" :key="name" :value="name" />
          </datalist>
        </div>
      </div>
      <div class="form-actions">
        <button class="btn primary" :disabled="form.busy" @click="submit">保存</button>
        <button class="btn text" @click="form.open = false">取消</button>
        <span v-if="form.editing" class="muted small">{{ form.key }} · 学号不可改</span>
        <span v-else-if="form.role !== 'ADMIN'" class="muted small">使用者不用设密码，首次登录自动建号</span>
      </div>
    </div>

    <p v-if="notice.text" class="notice" :class="notice.type">{{ notice.text }}</p>

    <div class="batch-bar">
      <label class="select-all">
        <input type="checkbox" :checked="allSelected" @change="toggleSelectAll" />
        本页全选
      </label>
      <span class="muted small">已选 {{ selected.length }} 人</span>
      <span class="batch-actions">
        <button class="btn" :disabled="batchBusy || !selected.length" @click="runBatch('enable')">批量启用</button>
        <button class="btn" :disabled="batchBusy || !selected.length" @click="runBatch('disable')">批量停用</button>
        <button class="btn text danger" :disabled="batchBusy || !selected.length" @click="runBatch('delete')">
          批量删除
        </button>
        <button v-if="selected.length" class="btn text" :disabled="batchBusy" @click="selected = []">取消选择</button>
      </span>
    </div>

    <div class="table-wrap">
      <table class="grid">
        <thead>
          <tr>
            <th class="col-check"></th>
            <th>姓名 / 学号</th>
            <th>所属机构</th>
            <th>学科</th>
            <th>角色</th>
            <th>状态</th>
            <th>最近登录</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.key" :class="{ picked: selected.includes(row.key) }">
            <td class="col-check" data-label="选择">
              <input
                v-if="canSelect(row)"
                type="checkbox"
                :checked="selected.includes(row.key)"
                @change="toggleSelect(row)"
              />
              <span v-else class="muted">—</span>
            </td>
            <td class="who" data-label="姓名 / 学号">
              <strong>{{ row.name || '-' }}</strong>
              <span class="muted small">{{ row.username }}</span>
            </td>
            <td data-label="机构">{{ row.org || '-' }}</td>
            <td data-label="学科" class="subjects-cell">
              <span v-for="name in parseSubjects(row.subjects).slice(0, 2)" :key="name" class="subject-chip">
                {{ name }}
              </span>
              <span v-if="parseSubjects(row.subjects).length > 2" class="muted small">
                +{{ parseSubjects(row.subjects).length - 2 }}
              </span>
              <span v-if="!parseSubjects(row.subjects).length" class="muted">-</span>
            </td>
            <td data-label="角色">
              <span class="role-chip" :class="row.role === 'ADMIN' ? 'admin' : 'user'">
                {{ roleText[row.role] || row.role }}
              </span>
            </td>
            <td data-label="状态">
              <span class="state-chip" :class="statusOf(row).cls">{{ statusOf(row).text }}</span>
            </td>
            <td class="muted" data-label="最近登录">{{ formatTime(row.lastLoginAt) }}</td>
            <td class="ops" data-label="操作">
              <template v-if="canSelect(row) && !isSelf(row)">
                <button class="btn text" :disabled="busyKey === row.key" @click="openForm(row)">编辑</button>
                <button class="btn text" :disabled="busyKey === row.key" @click="toggleEnabled(row)">
                  {{ row.enabled ? '停用' : '启用' }}
                </button>
                <template v-if="superUser">
                  <button
                    v-if="row.role === 'ADMIN'"
                    class="btn text"
                    :disabled="busyKey === row.key"
                    @click="resetPassword(row)"
                  >
                    重置密码
                  </button>
                  <button class="btn text" :disabled="busyKey === row.key" @click="switchRole(row)">
                    {{ row.role === 'ADMIN' ? '降为使用者' : '设为管理者' }}
                  </button>
                </template>
                <button class="btn text danger" :disabled="busyKey === row.key" @click="remove(row)">删除</button>
              </template>
              <span v-else-if="isSelf(row)" class="muted small">当前账号</span>
              <span v-else-if="!superUser && row.role === 'ADMIN'" class="muted">—</span>
            </td>
          </tr>
          <tr v-if="!rows.length && !loading">
            <td colspan="8" class="muted empty-row">还没有人员，先「新增」或「一键上传信息库」</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="pager">
      <button class="btn text" :disabled="page <= 1" @click="load(page - 1)">上一页</button>
      <span class="muted">第 {{ page }} / {{ totalPages }} 页，共 {{ total }} 人</span>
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

.title-line {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.title-line h2 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.toolbar input,
.toolbar select {
  max-width: 180px;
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

.inline-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  margin-bottom: 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fafbfd;
}

.form-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.form-row > input,
.form-row > select {
  flex: 1 1 200px;
  min-width: 0;
}

.subject-field {
  display: flex;
  flex: 1 1 100%;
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

.form-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.batch-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 12px;
  margin: 0 0 10px;
  background: #f7f9fc;
  border: 1px solid var(--line);
  border-radius: 8px;
}

.batch-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.select-all {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  cursor: pointer;
}

.table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.table-wrap .grid {
  border: 0;
  min-width: 860px;
}

.col-check {
  width: 34px;
  text-align: center;
}

tr.picked td {
  background: #eef4ff;
}

.who {
  display: table-cell;
}

.who strong {
  font-weight: 600;
  margin-right: 6px;
}

.who .small {
  font-size: 12px;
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

.role-chip {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
}

.role-chip.admin {
  background: #f3ecff;
  color: #6d28d9;
}

.role-chip.user {
  background: #f1f3f5;
  color: #4b5563;
}

.state-chip {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
}

.state-chip.on {
  background: #e8f8ef;
  color: #157347;
}

.state-chip.off {
  background: #fdecec;
  color: #c0392b;
}

.state-chip.idle {
  background: #f1f3f5;
  color: #6b7280;
}

.ops {
  white-space: nowrap;
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  margin-top: 12px;
  flex-wrap: wrap;
}

@media (max-width: 720px) {
  .list-card {
    padding: 12px;
  }

  .card-head {
    flex-direction: column;
    align-items: stretch;
  }

  .toolbar {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 8px;
  }

  .toolbar input,
  .toolbar select {
    grid-column: 1 / -1;
    width: 100%;
    max-width: none;
    padding: 10px 12px;
  }

  .toolbar .btn {
    width: 100%;
  }

  .form-row > input,
  .form-row > select,
  .subject-field {
    flex: 1 1 100%;
  }

  .batch-bar {
    padding: 8px 10px;
  }

  .table-wrap {
    border: 0;
  }

  /* 手机上改成卡片：一行一个人，字段名在左、值在右 */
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
    position: relative;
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
    white-space: normal;
  }

  .table-wrap .grid td::before {
    content: attr(data-label);
    flex: none;
    color: var(--ink-2);
    font-size: 12px;
    text-align: left;
  }

  /* 姓名那一行当标题，不再重复「姓名 / 学号」标签 */
  .table-wrap .grid td.who {
    display: flex;
    justify-content: flex-start;
    gap: 6px;
    padding-right: 34px;
    font-size: 15px;
  }

  .table-wrap .grid td.who::before {
    content: none;
  }

  .table-wrap .grid td.col-check {
    position: absolute;
    top: 10px;
    right: 10px;
    width: auto;
    padding: 0;
  }

  .table-wrap .grid td.col-check::before {
    content: none;
  }

  .table-wrap .grid td.ops {
    justify-content: flex-end;
    gap: 4px;
    padding-top: 6px;
    border-top: 1px dashed var(--line);
    margin-top: 6px;
  }

  .table-wrap .grid td.ops::before {
    content: none;
  }

  .table-wrap .grid td.empty-row {
    display: block;
    text-align: center;
    padding: 16px 0;
  }
}
</style>

