<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, formatTime, isSuper } from '../api'

const superUser = isSuper()
const rows = ref([])
const loading = ref(false)
const keyword = ref('')
const role = ref('')
const notice = reactive({ text: '', type: '' })
const busyId = ref(null)

const subjectOptions = ref([])
const form = reactive({ open: false, name: '', studentNo: '', password: '', subjects: [], role: 'USER', busy: false })

const selectedIds = ref([])
const batchBusy = ref(false)

const roleText = { ADMIN: '管理者', USER: '使用者', SUPER: '超级管理员' }

const selectableRows = computed(() =>
  rows.value.filter((user) => superUser || user.role !== 'ADMIN')
)
const allSelected = computed(
  () => selectableRows.value.length > 0 && selectedIds.value.length === selectableRows.value.length
)
const someSelected = computed(() => selectedIds.value.length > 0 && !allSelected.value)
const selectedCount = computed(() => selectedIds.value.length)

onMounted(() => {
  loadSubjects()
  load()
})

async function loadSubjects() {
  try {
    const data = await api.subjectsAdmin({ page: 1, size: 500 })
    subjectOptions.value = (data.rows || []).map((item) => item.name)
  } catch (e) {
    subjectOptions.value = []
  }
}

async function load() {
  loading.value = true
  try {
    rows.value = await api.adminUsers({ keyword: keyword.value.trim(), role: role.value })
    // 刷新后只保留这一页里还能操作的账号
    const alive = new Set(selectableRows.value.map((u) => u.id))
    selectedIds.value = selectedIds.value.filter((id) => alive.has(id))
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    loading.value = false
  }
}

function isSelected(user) {
  return selectedIds.value.includes(user.id)
}

function toggleSelect(user) {
  if (user.role === 'ADMIN' && !superUser) return
  const list = selectedIds.value.slice()
  const index = list.indexOf(user.id)
  if (index >= 0) list.splice(index, 1)
  else list.push(user.id)
  selectedIds.value = list
}

function toggleSelectAll() {
  selectedIds.value = allSelected.value ? [] : selectableRows.value.map((u) => u.id)
}

async function runBatch(action) {
  if (!selectedIds.value.length) {
    notice.text = '请先勾选要操作的账号（表头的复选框可一键全选）'
    notice.type = 'error'
    return
  }
  const verb = action === 'delete' ? '删除' : action === 'enable' ? '启用' : '停用'
  if (!window.confirm(`确定${verb}选中的 ${selectedIds.value.length} 个使用者账号？`)) return
  batchBusy.value = true
  try {
    const result = await api.batchUsers(action, selectedIds.value)
    notice.text = result.message
    notice.type = 'success'
    selectedIds.value = []
    await load()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    batchBusy.value = false
  }
}

function openForm() {
  form.open = true
  form.name = ''
  form.studentNo = ''
  form.password = ''
  form.subjects = []
  form.role = 'USER'
  loadSubjects()
}

function toggleSubject(item) {
  const list = form.subjects.slice()
  const index = list.indexOf(item)
  if (index >= 0) list.splice(index, 1)
  else list.push(item)
  form.subjects = list
}

async function submit() {
  if (!form.name.trim() || !form.studentNo.trim() || !form.password) {
    notice.text = '姓名、账号、密码都要填'
    notice.type = 'error'
    return
  }
  const makeAdmin = superUser && form.role === 'ADMIN'
  if (!makeAdmin && !form.subjects.length) {
    notice.text = '请从科目库里给这个账号勾选至少一个科目'
    notice.type = 'error'
    return
  }
  form.busy = true
  try {
    await api.addUser({
      name: form.name.trim(),
      studentNo: form.studentNo.trim(),
      password: form.password,
      subjects: form.subjects,
      role: makeAdmin ? 'ADMIN' : 'USER'
    })
    notice.text = makeAdmin
      ? `已把「${form.name.trim()}」设为管理者账号`
      : `已为「${form.name.trim()}」开通账号`
    notice.type = 'success'
    form.open = false
    form.role = 'USER'
    await load()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    form.busy = false
  }
}

/** 超级管理员调整角色：使用者 ↔ 管理者 */
async function switchRole(user) {
  const next = user.role === 'ADMIN' ? 'USER' : 'ADMIN'
  const text = next === 'ADMIN' ? '设为管理者（可使用表格库与全部管理功能）' : '降为使用者（按信息库学科检索）'
  if (!window.confirm(`确定把「${user.name || user.username}」${text}？`)) return
  busyId.value = user.id
  try {
    await api.updateUser(user.id, { role: next })
    notice.text = next === 'ADMIN' ? '已设为管理者' : '已降为使用者'
    notice.type = 'success'
    await load()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyId.value = null
  }
}

async function toggleEnabled(user) {
  busyId.value = user.id
  try {
    await api.updateUser(user.id, { enabled: !user.enabled })
    await load()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyId.value = null
  }
}

async function resetPassword(user) {
  const value = window.prompt(`给「${user.name || user.username}」设置新密码（8–32 位，字母+数字）`, '')
  if (!value) return
  busyId.value = user.id
  try {
    await api.updateUser(user.id, { password: value.trim() })
    notice.text = '密码已重置'
    notice.type = 'success'
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyId.value = null
  }
}

async function remove(user) {
  if (!window.confirm(`确定删除账号「${user.name || user.username}」？`)) return
  busyId.value = user.id
  try {
    await api.removeUser(user.id)
    notice.text = '已删除'
    notice.type = 'success'
    await load()
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyId.value = null
  }
}
</script>

<template>
  <section class="panel list-card">
    <div class="card-head">
      <h2>使用者</h2>
      <div class="toolbar">
        <input v-model="keyword" type="text" placeholder="按姓名 / 学号搜索" @keyup.enter="load" />
        <select v-model="role" @change="load">
          <option value="">全部角色</option>
          <option value="USER">使用者</option>
          <option value="ADMIN">管理者</option>
        </select>
        <button class="btn" @click="load">刷新</button>
      </div>
    </div>

    <p v-if="notice.text" class="notice" :class="notice.type">{{ notice.text }}</p>

    <div class="batch-bar">
      <label class="select-all">
        <input type="checkbox" :checked="allSelected" :indeterminate="someSelected" @change="toggleSelectAll" />
        一键全选
      </label>
      <span class="muted small">已选中 {{ selectedCount }} 个使用者</span>
      <button class="btn" :disabled="batchBusy || !selectedCount" @click="runBatch('enable')">批量启用</button>
      <button class="btn" :disabled="batchBusy || !selectedCount" @click="runBatch('disable')">批量停用</button>
      <button class="btn text danger" :disabled="batchBusy || !selectedCount" @click="runBatch('delete')">批量删除</button>
      <button v-if="selectedCount" class="btn text" :disabled="batchBusy" @click="selectedIds = []">取消选择</button>
    </div>

    <div class="table-wrap">
      <table class="grid">
      <thead>
        <tr>
          <th class="col-check">
            <input type="checkbox" :checked="allSelected" @change="toggleSelectAll" title="选中全部使用者" />
          </th>
          <th>#</th>
          <th>姓名</th>
          <th>账号（学号）</th>
          <th>角色</th>
          <th>可查科目</th>
          <th>状态</th>
          <th>最近登录</th>
          <th>操作</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(user, index) in rows" :key="user.id" :class="{ picked: isSelected(user) }">
          <td class="col-check">
            <input
              v-if="superUser || user.role !== 'ADMIN'"
              type="checkbox"
              :checked="isSelected(user)"
              @change="toggleSelect(user)"
            />
            <span v-else class="muted">—</span>
          </td>
          <td class="rowno">{{ index + 1 }}</td>
          <td>{{ user.name || '-' }}</td>
          <td>{{ user.username }}</td>
          <td>{{ roleText[user.role] || user.role }}</td>
          <td>{{ (user.subjects || []).join('、') || (user.role === 'ADMIN' ? '全部科目' : '-') }}</td>
          <td>{{ user.enabled ? '正常' : '已停用' }}</td>
          <td class="muted">{{ formatTime(user.lastLoginAt) }}</td>
          <td class="ops">
            <template v-if="superUser || user.role !== 'ADMIN'">
              <button class="btn text" :disabled="busyId === user.id" @click="toggleEnabled(user)">
                {{ user.enabled ? '停用' : '启用' }}
              </button>
              <button class="btn text danger" :disabled="busyId === user.id" @click="remove(user)">删除</button>
              <template v-if="superUser">
                <button class="btn text" :disabled="busyId === user.id" @click="resetPassword(user)">重置密码</button>
                <button class="btn text" :disabled="busyId === user.id" @click="switchRole(user)">
                  {{ user.role === 'ADMIN' ? '降为使用者' : '设为管理者' }}
                </button>
              </template>
            </template>
          </td>
        </tr>
        <tr v-if="!rows.length && !loading">
          <td colspan="9" class="muted">还没有数据</td>
        </tr>
      </tbody>
      </table>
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
}

.subject-block {
  margin: -6px 0 12px;
}

.subject-block .subject-grid {
  margin-top: 8px;
}

.batch-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 12px;
  margin: 0 0 12px;
  background: #f7f9fc;
  border: 1px solid var(--line);
  border-radius: 8px;
}

.select-all {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  cursor: pointer;
}

.col-check {
  width: 34px;
  text-align: center;
}

tr.picked td {
  background: #eef4ff;
}

.users-tip {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
}

.table-wrap .grid {
  min-width: 820px;
}

@media (max-width: 720px) {
  .card-head {
    flex-direction: column;
    align-items: stretch;
  }

  .toolbar {
    flex-direction: column;
    align-items: stretch;
  }

  .toolbar input,
  .toolbar select,
  .toolbar .btn {
    width: 100%;
  }

  .batch-bar {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 8px;
  }

  .batch-bar .select-all,
  .batch-bar .muted {
    grid-column: 1 / -1;
  }

  .batch-bar .btn {
    width: 100%;
  }

  .table-wrap .grid {
    min-width: 480px;
    font-size: 12px;
  }

  /* 手机上藏起「可查科目」「最近登录」，账号状态和操作留在第一屏 */
  .table-wrap .grid th:nth-child(6),
  .table-wrap .grid td:nth-child(6),
  .table-wrap .grid th:nth-child(8),
  .table-wrap .grid td:nth-child(8) {
    display: none;
  }
}
</style>


