<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, downloadSubjectTemplate, formatTime } from '../api'

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const keyword = ref('')
const loading = ref(false)
const notice = reactive({ text: '', type: '' })
const busyId = ref(null)
const importInput = ref(null)
const importing = ref(false)

const form = reactive({ open: false, id: null, name: '', remark: '', busy: false })

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / size)))

onMounted(() => load(1))

async function load(p = 1) {
  loading.value = true
  try {
    const data = await api.subjectsAdmin({ page: p, size, keyword: keyword.value.trim() })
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

function openForm(item) {
  form.open = true
  form.id = item ? item.id : null
  form.name = item?.name || ''
  form.remark = item?.remark || ''
}

async function submit() {
  if (!form.name.trim()) {
    notice.text = '科目名称要填'
    notice.type = 'error'
    return
  }
  form.busy = true
  try {
    const body = { name: form.name.trim(), remark: form.remark.trim() }
    if (form.id) await api.updateSubject(form.id, body)
    else await api.addSubject(body)
    notice.text = form.id ? '已保存' : '已添加到科目库'
    notice.type = 'success'
    form.open = false
    await load(page.value)
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    form.busy = false
  }
}

async function toggleEnabled(item) {
  busyId.value = item.id
  try {
    await api.updateSubject(item.id, { name: item.name, remark: item.remark || '', enabled: !item.enabled })
    notice.text = item.enabled ? `已停用「${item.name}」，新注册时不再出现` : `已启用「${item.name}」`
    notice.type = 'success'
    await load(page.value)
  } catch (e) {
    notice.text = e.message
    notice.type = 'error'
  } finally {
    busyId.value = null
  }
}

async function remove(item) {
  if (!window.confirm(`确定从科目库删除「${item.name}」？已有账号的学科不受影响。`)) return
  busyId.value = item.id
  try {
    await api.removeSubject(item.id)
    notice.text = '已删除'
    notice.type = 'success'
    await load(page.value)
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
    const result = await api.importSubjects(payload)
    notice.text = `科目库导入完成：新增 ${result.created} 个，跳过 ${result.skipped} 个${
      result.errors?.length ? `；${result.errors.slice(0, 3).join('；')}` : ''
    }`
    notice.type = 'success'
    await load(1)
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
    const { blob, fileName } = await downloadSubjectTemplate()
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
      <h2>科目库</h2>
      <div class="toolbar">
        <input v-model="keyword" type="text" placeholder="按科目名搜索" @keyup.enter="load(1)" />
        <button class="btn" @click="load(1)">搜索</button>
        <button class="btn primary" @click="openForm(null)">新增科目</button>
        <button class="btn" :disabled="importing" @click="pickImport">
          <span v-if="importing" class="spinner"></span>
          <span v-else>一键上传科目库</span>
        </button>
        <button class="btn text" @click="downloadTemplate">下载模板</button>
        <input ref="importInput" class="hidden-input" type="file" accept=".xlsx,.xls" @change="onImport" />
      </div>
    </div>

    <div v-if="form.open" class="inline-form">
      <input v-model="form.name" type="text" placeholder="科目名称，如 经济学基础" />
      <input v-model="form.remark" type="text" placeholder="备注（可选）" />
      <button class="btn primary" :disabled="form.busy" @click="submit">保存</button>
      <button class="btn text" @click="form.open = false">取消</button>
    </div>

    <p v-if="notice.text" class="notice" :class="notice.type">{{ notice.text }}</p>

    <div class="table-wrap">
      <table class="grid">
        <thead>
          <tr>
            <th>#</th>
            <th>科目名称</th>
            <th>备注</th>
            <th>状态</th>
            <th>更新时间</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(item, index) in rows" :key="item.id">
            <td class="rowno">{{ (page - 1) * size + index + 1 }}</td>
            <td>{{ item.name }}</td>
            <td class="muted">{{ item.remark || '-' }}</td>
            <td>{{ item.enabled ? '启用' : '停用' }}</td>
            <td class="muted">{{ formatTime(item.updatedAt || item.createdAt) }}</td>
            <td class="ops">
              <button class="btn text" :disabled="busyId === item.id" @click="openForm(item)">编辑</button>
              <button class="btn text" :disabled="busyId === item.id" @click="toggleEnabled(item)">
                {{ item.enabled ? '停用' : '启用' }}
              </button>
              <button class="btn text danger" :disabled="busyId === item.id" @click="remove(item)">删除</button>
            </td>
          </tr>
          <tr v-if="!rows.length && !loading">
            <td colspan="6" class="muted">科目库还是空的，先「新增科目」或「一键上传科目库」，否则使用者登录后查不到任何表</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="pager">
      <button class="btn text" :disabled="page <= 1" @click="load(page - 1)">上一页</button>
      <span class="muted">第 {{ page }} / {{ totalPages }} 页，共 {{ total }} 个科目</span>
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

.scope-note {
  margin: 0 0 12px;
}

.table-wrap .grid {
  min-width: 620px;
}

.ops {
  white-space: nowrap;
}

@media (max-width: 720px) {
  .card-head {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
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

  .inline-form input {
    flex: 1 1 100%;
    min-width: 0;
  }

  .table-wrap .grid {
    min-width: 540px;
  }
}
</style>
