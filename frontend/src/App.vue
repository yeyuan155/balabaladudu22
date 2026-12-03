<script setup>
import { computed, onMounted, ref } from 'vue'
import TemplateView from './views/TemplateView.vue'
import SearchWorkbenchView from './views/SearchWorkbenchView.vue'
import AdminLibraryView from './views/AdminLibraryView.vue'
import LoginView from './views/LoginView.vue'
import AdminAccountsView from './views/AdminAccountsView.vue'
import { api, clearSession, getCurrentUser, isAdmin, isSuper } from './api'

const user = ref(getCurrentUser())
const tab = ref('template')
const notice = ref('')

const announce = ref({ content: '', updatedAt: null, updatedBy: null })
const announceOpen = ref(false)
const announceEditing = ref(false)
const announceDraft = ref('')
const announceSaving = ref(false)

const admin = computed(() => isAdmin(user.value))
const superUser = computed(() => isSuper(user.value))

// 本人改密码（超级管理员口令由部署文件维护，不在界面改）
const pwdOpen = ref(false)
const pwdSaving = ref(false)
const pwdError = ref('')
const pwd = ref({ old: '', next: '', confirm: '' })

function openPwd() {
  pwd.value = { old: '', next: '', confirm: '' }
  pwdError.value = ''
  pwdOpen.value = true
}

function closePwd() {
  if (pwdSaving.value) return
  pwdOpen.value = false
}

async function savePwd() {
  if (pwdSaving.value) return
  if (!pwd.value.old) {
    pwdError.value = '请输入原密码'
    return
  }
  if (pwd.value.next !== pwd.value.confirm) {
    pwdError.value = '两次输入的新密码不一致'
    return
  }
  if (!/^(?=.*[A-Za-z])(?=.*\d)[A-Za-z0-9!@#$%^&*._-]{8,32}$/.test(pwd.value.next)) {
    pwdError.value = '新密码需 8–32 位，且同时包含字母和数字'
    return
  }
  pwdSaving.value = true
  pwdError.value = ''
  try {
    await api.changePassword(pwd.value.old, pwd.value.next)
    pwdOpen.value = false
    clearSession()
    user.value = null
    notice.value = '密码已修改，请用新密码重新登录'
  } catch (e) {
    pwdError.value = e.message
  } finally {
    pwdSaving.value = false
  }
}

const tabs = computed(() => {
  if (!user.value) return []
  if (admin.value) {
    return [
      { key: 'template', label: '查询答案' },
      { key: 'search', label: '检索' },
      { key: 'library', label: '表格库' },
      { key: 'accounts', label: '信息库' }
    ]
  }
  return [
    { key: 'template', label: '查询答案' },
    { key: 'search', label: '检索' }
  ]
})

function onLoggedIn() {
  user.value = getCurrentUser()
  tab.value = 'template'
  notice.value = ''
  loadAnnouncement(true)
}

function logout() {
  clearSession()
  user.value = null
  tab.value = 'template'
  announceOpen.value = false
  announceEditing.value = false
}

/** 登录后拉一次公告；popup=true 时直接弹窗（公告为空就不弹） */
async function loadAnnouncement(popup = false) {
  if (!user.value) return
  try {
    const data = await api.announcement()
    announce.value = data || { content: '' }
    if (popup && (data?.content || '').trim()) announceOpen.value = true
  } catch (e) {
    // 公告读不到不影响主要功能
  }
}

function openAnnounce() {
  announceEditing.value = false
  announceOpen.value = true
}

function startEditAnnounce() {
  announceDraft.value = announce.value.content || ''
  announceEditing.value = true
}

async function saveAnnounce() {
  announceSaving.value = true
  try {
    const data = await api.saveAnnouncement(announceDraft.value)
    announce.value = data || { content: announceDraft.value }
    announceEditing.value = false
  } catch (e) {
    notice.value = e.message
  } finally {
    announceSaving.value = false
  }
}

function closeAnnounce() {
  announceOpen.value = false
  announceEditing.value = false
}

onMounted(() => {
  window.addEventListener('tablehub:unauthorized', () => {
    clearSession()
    user.value = null
    notice.value = '登录状态已失效，请重新登录'
  })
  // 刷新页面时保持登录态，也要再弹一次公告
  if (user.value) loadAnnouncement(true)
})
</script>

<template>
  <div class="app" :class="{ 'is-guest': !user }">
    <header class="topbar">
      <div class="brand"><span class="logo">▦</span><span class="brand-text">表格库检索</span></div>

      <nav v-if="user" class="tabs">
        <button
          v-for="item in tabs"
          :key="item.key"
          :class="{ active: tab === item.key }"
          @click="tab = item.key"
        >
          {{ item.label }}
        </button>
      </nav>

      <div v-if="user" class="who">
        <span v-if="!superUser" class="who-name">{{ user.name || user.username }}</span>
        <span v-if="!superUser" class="role" :class="{ admin }">{{ admin ? '管理者' : '使用者' }}</span>
        <button v-if="superUser" class="btn text" @click="openAnnounce">公告</button>
        <button v-if="admin && !superUser" class="btn text" @click="openPwd">改密码</button>
        <button class="btn text" @click="logout">退出</button>
      </div>
    </header>

    <main>
      <LoginView v-if="!user" @logged-in="onLoggedIn" />
      <template v-else>
        <p v-if="notice" class="notice error">{{ notice }}</p>
        <TemplateView v-if="tab === 'template'" :user="user" />
        <SearchWorkbenchView v-else-if="tab === 'search'" :is-admin="admin" />
        <AdminLibraryView v-else-if="tab === 'library'" />
        <AdminAccountsView v-else />
      </template>
    </main>

    <!-- 登录公告：所有人登录后自动弹出，只有超级管理员能改 -->
    <div v-if="announceOpen" class="modal-mask" @click.self="closeAnnounce">
      <div class="modal-card" role="dialog" aria-modal="true" aria-label="公告">
        <div class="modal-head">
          <h3>公告</h3>
          <button class="btn text" @click="closeAnnounce">关闭</button>
        </div>
        <div v-if="!announceEditing" class="modal-body announce-text">{{ announce.content }}</div>
        <textarea
          v-else
          v-model="announceDraft"
          class="modal-edit"
          rows="8"
          maxlength="4000"
          placeholder="写公告内容，清空保存即关闭公告"
        ></textarea>
        <div class="modal-foot">
          <template v-if="announceEditing">
            <button class="btn primary" :disabled="announceSaving" @click="saveAnnounce">
              <span v-if="announceSaving" class="spinner"></span>
              <span v-else>保存</span>
            </button>
            <button class="btn text" :disabled="announceSaving" @click="announceEditing = false">取消</button>
          </template>
          <template v-else>
            <button v-if="superUser" class="btn text" @click="startEditAnnounce">编辑公告</button>
            <button class="btn primary" @click="closeAnnounce">知道了</button>
          </template>
        </div>
      </div>
    </div>

    <!-- 本人改密码：改完旧登录态立即失效，强制用新密码重新登录 -->
    <div v-if="pwdOpen" class="modal-mask" @click.self="closePwd">
      <div class="modal-card" role="dialog" aria-modal="true" aria-label="修改密码">
        <div class="modal-head">
          <h3>修改密码</h3>
          <button class="btn text" :disabled="pwdSaving" @click="closePwd">关闭</button>
        </div>
        <div class="modal-body pwd-form">
          <label>
            <span>原密码</span>
            <input v-model="pwd.old" type="password" autocomplete="current-password" />
          </label>
          <label>
            <span>新密码</span>
            <input
              v-model="pwd.next"
              type="password"
              autocomplete="new-password"
              placeholder="8–32 位，字母 + 数字"
            />
          </label>
          <label>
            <span>确认新密码</span>
            <input v-model="pwd.confirm" type="password" autocomplete="new-password" />
          </label>
          <p v-if="pwdError" class="notice error">{{ pwdError }}</p>
          <p class="pwd-tip">修改成功后当前登录会失效，需要用新密码重新登录；其他人手上这张账号的旧登录状态也会一起作废。</p>
        </div>
        <div class="modal-foot">
          <button class="btn primary" :disabled="pwdSaving" @click="savePwd">
            <span v-if="pwdSaving" class="spinner"></span>
            <span v-else>保存</span>
          </button>
          <button class="btn text" :disabled="pwdSaving" @click="closePwd">取消</button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 公告弹窗 */
.modal-mask {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(15, 23, 42, 0.45);
}

.modal-card {
  width: 100%;
  max-width: 520px;
  max-height: 80vh;
  display: flex;
  flex-direction: column;
  background: #fff;
  border-radius: 14px;
  box-shadow: 0 18px 48px rgba(15, 23, 42, 0.25);
  overflow: hidden;
}

.modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 18px;
  border-bottom: 1px solid var(--line);
}

.modal-head h3 {
  margin: 0;
  font-size: 15px;
}

.modal-body {
  padding: 16px 18px;
  overflow-y: auto;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink);
}

.announce-text {
  white-space: pre-line;
  word-break: break-word;
}

.modal-edit {
  margin: 14px 18px;
  padding: 10px 12px;
  min-height: 160px;
  border: 1px solid #dcdfe6;
  border-radius: 10px;
  font: inherit;
  font-size: 13px;
  line-height: 1.7;
  resize: vertical;
}

.modal-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding: 12px 18px;
  border-top: 1px solid var(--line);
  background: #fafbfd;
}

/* 改密码表单 */
.pwd-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pwd-form label {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
  color: var(--muted);
}

.pwd-form input {
  height: 38px;
  padding: 0 12px;
  border: 1px solid #dcdfe6;
  border-radius: 10px;
  font: inherit;
  font-size: 14px;
  color: var(--ink);
  background: #fff;
}

.pwd-form input:focus {
  outline: none;
  border-color: var(--brand, #2563eb);
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.12);
}

.pwd-tip {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--muted);
}

@media (max-width: 720px) {
  .modal-mask {
    padding: 12px;
    align-items: flex-end;
  }

  .modal-card {
    max-height: 86vh;
    border-radius: 14px 14px 10px 10px;
  }
}

.topbar .who-name {
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 720px) {
  .topbar {
    flex-wrap: wrap;
    height: auto;
    padding: 10px 14px;
    gap: 10px;
  }

  .tabs {
    order: 3;
    width: 100%;
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
  }

  .tabs button {
    flex: 1;
    white-space: nowrap;
    padding: 8px 10px;
  }

  .who {
    margin-left: auto;
  }

  .who-name {
    max-width: 84px;
    font-size: 12px;
  }
}

@media (max-width: 360px) {
  .brand-text {
    display: none;
  }
}
</style>
