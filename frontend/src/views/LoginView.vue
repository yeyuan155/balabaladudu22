<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api, setSession } from '../api'

const emit = defineEmits(['logged-in'])

const mode = ref('student')
const busy = ref(false)
const studentNo = ref('')
const studentPassword = ref('')
const admin = reactive({ account: '', password: '' })
const notice = reactive({ text: '', type: 'error' })

// 学生登录方式：open=只填学号；password=学号+密码（首次用激活码设置）
const loginMode = ref('open')
const activating = ref(false)
const act = reactive({ studentNo: '', code: '', password: '', confirm: '' })

onMounted(async () => {
  try {
    const data = await api.loginMode()
    loginMode.value = data.studentLoginMode || 'open'
  } catch (e) {
    // 取不到就按本机默认（只填学号），不阻塞登录
  }
})

// 图形验证码：默认不显示；服务端判定"失败次数过多"（业务码 428）后再要求输入
const captcha = reactive({ visible: false, id: '', image: '', code: '', loading: false })

async function loadCaptcha() {
  captcha.loading = true
  try {
    const data = await api.captcha()
    captcha.id = data.id
    captcha.image = data.image
  } catch (e) {
    captcha.image = ''
  } finally {
    captcha.loading = false
  }
}

function requireCaptcha() {
  captcha.visible = true
  captcha.code = ''
  loadCaptcha()
}

function fail(text) {
  notice.text = text
  notice.type = 'error'
}

function switchMode(next) {
  mode.value = next
  notice.text = ''
}

/** 接口返回后统一处理：需要验证码就亮出来，需要换图就重取 */
function handleLoginError(e) {
  fail(e.message)
  if (e.code === 428) {
    requireCaptcha()
  } else if (captcha.visible) {
    captcha.code = ''
    loadCaptcha()
  }
}

async function loginAsStudent() {
  if (!studentNo.value.trim()) {
    fail('请输入学号')
    return
  }
  if (loginMode.value === 'password' && !studentPassword.value) {
    fail('请输入密码（第一次使用请先用激活码设置密码）')
    return
  }
  if (captcha.visible && !captcha.code.trim()) {
    fail('请输入图片中的验证码')
    return
  }
  busy.value = true
  notice.text = ''
  try {
    const data = await api.login(studentNo.value.trim(), studentPassword.value, captcha.id, captcha.code.trim())
    setSession(data)
    emit('logged-in', data)
  } catch (e) {
    handleLoginError(e)
  } finally {
    busy.value = false
  }
}

/** 用激活码设置密码：成功后直接进入系统 */
async function activateAccount() {
  if (!act.studentNo.trim()) {
    fail('请输入学号')
    return
  }
  if (!act.code.trim()) {
    fail('请输入管理者发的激活码')
    return
  }
  if (!act.password) {
    fail('请设置密码（8–32 位，字母+数字）')
    return
  }
  if (act.password !== act.confirm) {
    fail('两次输入的密码不一致')
    return
  }
  busy.value = true
  notice.text = ''
  try {
    const data = await api.activate(act.studentNo.trim(), act.code.trim(), act.password)
    setSession(data)
    emit('logged-in', data)
  } catch (e) {
    fail(e.message)
  } finally {
    busy.value = false
  }
}

async function loginAsAdmin() {
  if (!admin.account.trim() || !admin.password) {
    fail('请输入管理者账号和密码')
    return
  }
  if (captcha.visible && !captcha.code.trim()) {
    fail('请输入图片中的验证码')
    return
  }
  busy.value = true
  notice.text = ''
  try {
    const data = await api.login(admin.account.trim(), admin.password, captcha.id, captcha.code.trim())
    setSession(data)
    emit('logged-in', data)
  } catch (e) {
    handleLoginError(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="auth-wrap">
    <div class="auth-card">
      <div class="auth-head">
        <span class="logo">▦</span>
        <div>
          <h1>表格库检索</h1>
          <p class="sub">{{ loginMode === 'password' ? '学号 + 密码登录，首次用激活码设置' : '输入学号即可进入，无需注册' }}</p>
        </div>
      </div>

      <div class="auth-tabs">
        <button :class="{ active: mode === 'student' }" @click="switchMode('student')">学生</button>
        <button :class="{ active: mode === 'admin' }" @click="switchMode('admin')">管理者</button>
      </div>

      <form v-if="mode === 'student' && !activating" class="auth-form" @submit.prevent="loginAsStudent">
        <input
          v-model="studentNo"
          type="text"
          inputmode="text"
          placeholder="学号"
          autocomplete="username"
          @keyup.enter="loginAsStudent"
        />
        <input
          v-if="loginMode === 'password'"
          v-model="studentPassword"
          type="password"
          placeholder="密码"
          autocomplete="current-password"
          @keyup.enter="loginAsStudent"
        />
        <div v-if="captcha.visible" class="captcha-row">
          <input
            v-model="captcha.code"
            type="text"
            maxlength="4"
            inputmode="text"
            placeholder="验证码"
            autocomplete="off"
            @keyup.enter="loginAsStudent"
          />
          <button type="button" class="captcha-img" :title="'看不清？点击换一张'" @click="loadCaptcha">
            <img v-if="captcha.image" :src="captcha.image" alt="验证码" />
            <span v-else>{{ captcha.loading ? '加载中…' : '点击获取' }}</span>
          </button>
        </div>
        <button class="btn primary block" type="submit" :disabled="busy">
          <span v-if="busy" class="spinner"></span>
          <span v-else>进入</span>
        </button>
        <p class="tip">学科范围由管理者在信息库中录入，登录后自动生效。</p>
        <p v-if="loginMode === 'password'" class="tip">
          第一次使用还没有密码？<button type="button" class="link" @click="activating = true; notice.text = ''">用激活码设置密码</button>
        </p>
      </form>

      <form v-else-if="mode === 'student'" class="auth-form" @submit.prevent="activateAccount">
        <p class="tip">输入管理者发给你的学号与一次性激活码，自己设一个密码。</p>
        <input v-model="act.studentNo" type="text" placeholder="学号" autocomplete="username" />
        <input v-model="act.code" type="text" placeholder="激活码（8 位）" autocomplete="off" />
        <input v-model="act.password" type="password" placeholder="设置密码（8–32 位，字母+数字）" autocomplete="new-password" />
        <input v-model="act.confirm" type="password" placeholder="再输一次密码" autocomplete="new-password" />
        <button class="btn primary block" type="submit" :disabled="busy">
          <span v-if="busy" class="spinner"></span>
          <span v-else>设置密码并进入</span>
        </button>
        <p class="tip">
          <button type="button" class="link" @click="activating = false; notice.text = ''">返回登录</button>
        </p>
      </form>

      <form v-else class="auth-form" @submit.prevent="loginAsAdmin">
        <input v-model="admin.account" type="text" placeholder="管理者账号" autocomplete="username" />
        <input v-model="admin.password" type="password" placeholder="密码" autocomplete="current-password" @keyup.enter="loginAsAdmin" />
        <div v-if="captcha.visible" class="captcha-row">
          <input
            v-model="captcha.code"
            type="text"
            maxlength="4"
            inputmode="text"
            placeholder="验证码"
            autocomplete="off"
            @keyup.enter="loginAsAdmin"
          />
          <button type="button" class="captcha-img" :title="'看不清？点击换一张'" @click="loadCaptcha">
            <img v-if="captcha.image" :src="captcha.image" alt="验证码" />
            <span v-else>{{ captcha.loading ? '加载中…' : '点击获取' }}</span>
          </button>
        </div>
        <button class="btn primary block" type="submit" :disabled="busy">
          <span v-if="busy" class="spinner"></span>
          <span v-else>登录</span>
        </button>
      </form>

      <p v-if="notice.text" class="notice error">{{ notice.text }}</p>
    </div>
  </div>
</template>

<style scoped>
.auth-wrap {
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding: 8vh 16px 40px;
}

.auth-card {
  width: 100%;
  max-width: 380px;
  padding: 26px 22px 20px;
  background: var(--panel);
  border: 1px solid var(--line);
  border-radius: 16px;
  box-shadow: var(--shadow);
}

.auth-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}

.auth-head .logo {
  display: inline-flex;
  width: 40px;
  height: 40px;
  align-items: center;
  justify-content: center;
  border-radius: 12px;
  background: linear-gradient(135deg, #2f6bff, #7aa2ff);
  color: #fff;
  font-size: 20px;
  flex: none;
}

.auth-head h1 {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.auth-head .sub {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--ink-2);
}

.auth-tabs {
  display: flex;
  gap: 4px;
  padding: 4px;
  margin-bottom: 14px;
  background: #f1f3f7;
  border-radius: 10px;
}

.auth-tabs button {
  flex: 1;
  border: 0;
  background: transparent;
  padding: 8px 0;
  border-radius: 8px;
  font-size: 14px;
  color: var(--ink-2);
  cursor: pointer;
  font-family: inherit;
}

.auth-tabs button.active {
  background: #fff;
  color: var(--ink);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(16, 24, 40, 0.1);
}

.auth-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.auth-form input {
  width: 100%;
  padding: 12px 14px;
  font-size: 16px;
}

.tip {
  margin: 0;
  font-size: 12px;
  color: var(--ink-2);
  line-height: 1.6;
}

.link {
  border: 0;
  background: none;
  padding: 0;
  font: inherit;
  color: #2f6bff;
  text-decoration: underline;
  cursor: pointer;
}

.captcha-row {
  display: flex;
  gap: 10px;
  align-items: stretch;
}

.captcha-row input {
  flex: 1 1 auto;
  min-width: 0;
  letter-spacing: 2px;
  text-transform: uppercase;
}

.captcha-img {
  flex: 0 0 132px;
  height: 46px;
  padding: 0;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #f4f6fa;
  overflow: hidden;
  cursor: pointer;
  font-size: 12px;
  color: var(--ink-2);
  font-family: inherit;
}

.captcha-img img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

@media (max-width: 480px) {
  .auth-wrap {
    padding: 24px 14px 32px;
  }

  .auth-card {
    padding: 20px 16px 16px;
  }
}
</style>
