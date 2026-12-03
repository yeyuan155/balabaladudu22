const TOKEN_KEY = 'tablehub.auth.token'
const USER_KEY = 'tablehub.auth.user'

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function getCurrentUser() {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || 'null')
  } catch (e) {
    return null
  }
}

export function setSession(data) {
  if (!data || !data.token) return
  const isSuper = data.role === 'SUPER'
  localStorage.setItem(TOKEN_KEY, data.token)
  localStorage.setItem(
    USER_KEY,
    JSON.stringify({
      id: data.id,
      username: data.username,
      name: data.name,
      // 超级管理员在界面上按管理者处理（全部权限），另存一个标记只用于显示身份
      role: isSuper ? 'ADMIN' : data.role,
      super: isSuper,
      subjects: data.subjects || []
    })
  )
}

export function clearSession() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USER_KEY)
}

export function isAdmin(user = getCurrentUser()) {
  return !!user && (user.role === 'ADMIN' || user.role === 'SUPER')
}

/** 超级管理员：拥有全部权限，可管理管理者与使用者，且不在账号列表里出现 */
export function isSuper(user = getCurrentUser()) {
  return !!user && (user.super === true || user.role === 'SUPER')
}

function buildQuery(params = {}) {
  const search = new URLSearchParams()
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') {
      search.append(key, value)
    }
  })
  return search.toString()
}

function authHeaders(extra = {}) {
  const headers = { ...extra }
  const token = getToken()
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  return headers
}

async function request(url, options = {}) {
  const headers = authHeaders(options.headers || {})
  const resp = await fetch(url, { ...options, headers })
  let payload
  try {
    payload = await resp.json()
  } catch (e) {
    throw new Error(`服务返回异常（HTTP ${resp.status}）`)
  }
  if (payload.code !== 0) {
    if (payload.code === 401) {
      clearSession()
      window.dispatchEvent(new CustomEvent('tablehub:unauthorized'))
    }
    const error = new Error(payload.message || '请求失败')
    error.code = payload.code
    throw error
  }
  return payload.data
}

function jsonBody(body) {
  return {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  }
}

export const api = {
  // ------------------------------------------------------------ 账号（学号直接登录，无注册）
  captcha: () => request('/api/auth/captcha'),
  /** 学生端是「只填学号」还是「学号 + 密码」 */
  loginMode: () => request('/api/auth/mode'),
  /** 学生用激活码设置密码；成功后直接返回登录态 */
  activate: (studentNo, code, password) =>
    request('/api/auth/activate', jsonBody({ studentNo, code, password })),
  login: (studentNo, password = '', captchaId = '', captchaCode = '') =>
    request('/api/auth/login', jsonBody({ studentNo, password, captchaId, captchaCode })),
  me: () => request('/api/auth/me'),
  /** 本人改密码：成功后所有旧令牌失效，需要重新登录 */
  changePassword: (oldPassword, newPassword) =>
    request('/api/auth/password', jsonBody({ oldPassword, newPassword })),

  // ------------------------------------------------------------ 检索（使用者可用 template）
  search: (params) => request('/api/search?' + buildQuery(params)),
  multiSearch: (body) => request('/api/search/multi', jsonBody(body)),
  templateSearch: (body) => request('/api/search/template', jsonBody(body)),
  /** 逐题匹配：科目 + 若干题干，直接回每题答案 */
  templateAnswers: (body) => request('/api/search/template/answers', jsonBody(body)),
  /** 只取命中的那一张小表（使用者模式：服务端按学科校验，别的行不下发） */
  blockRows: (body) => request('/api/search/block', jsonBody(body)),
  /**
   * 用本机 WPS/Excel 打开「只含这一张小表」的副本（使用者也能用）。
   * body: {assetId, sheetId, rowNo?, fromRow?, toRow?, keywords?, focusRow?, cells?, label?}
   * 服务端会新建工作簿只搬这一张小表，同一工作表里别的卷子不会出现在里面。
   */
  openBlock: (body) => request('/api/search/open', jsonBody(body)),
  batchSearch: (formData) => request('/api/search/batch', { method: 'POST', body: formData }),
  stats: () => request('/api/stats'),

  // ------------------------------------------------------------ 表格（管理者）
  listTables: (params) => request('/api/tables?' + buildQuery(params)),
  detail: (id) => request(`/api/tables/${id}`),
  rows: (id, sheetId, params) => request(`/api/tables/${id}/sheets/${sheetId}/rows?` + buildQuery(params)),
  locateRows: (id, sheetId, params) => request(`/api/tables/${id}/sheets/${sheetId}/locate?` + buildQuery(params)),
  /** 用本机 WPS/Excel 打开命中表：只高亮命中单元格，保留原排版；可指定小表区间与定位行 */
  openTable: (id, sheetId, params = {}) => {
    const { rows, cells, keywords, focusRow, fromRow, toRow } = params
    return request(
      `/api/tables/${id}/sheets/${sheetId}/open?` +
        buildQuery({
          rows: Array.isArray(rows) ? rows.join(',') : rows,
          cells,
          keywords: Array.isArray(keywords) ? keywords.join('|') : keywords,
          focusRow,
          fromRow,
          toRow
        }),
      { method: 'POST' }
    )
  },
  /** 某张表每张工作表的授权学科（管理者） */
  sheetSubjects: (id) => request(`/api/tables/${id}/sheet-subjects`),
  setSheetSubjects: (id, sheetId, subjectIds) =>
    request(`/api/tables/${id}/sheets/${sheetId}/subjects`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ subjectIds })
    }),
  upload: (formData) => request('/api/tables/upload', { method: 'POST', body: formData }),
  /** 异步上传：立刻返回任务，解析在后台跑，用 uploadJob 轮询进度 */
  uploadAsync: (formData) => request('/api/tables/upload/async', { method: 'POST', body: formData }),
  uploadJob: (jobId) => request(`/api/tables/upload/jobs/${jobId}`),
  reparse: (id) => request(`/api/tables/${id}/reparse`, { method: 'POST' }),
  remove: (id) => request(`/api/tables/${id}`, { method: 'DELETE' }),

  // ------------------------------------------------------------ 管理者：使用者账号
  adminUsers: (params) => request('/api/admin/users?' + buildQuery(params)),
  addUser: (body) => request('/api/admin/users', jsonBody(body)),
  updateUser: (id, body) =>
    request(`/api/admin/users/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    }),
  removeUser: (id) => request(`/api/admin/users/${id}`, { method: 'DELETE' }),
  /** 批量操作使用者：action = disable | enable | delete */
  batchUsers: (action, ids) => request('/api/admin/users/batch', jsonBody({ action, ids })),

  // ------------------------------------------------------------ 管理者：人员（信息库 + 账号合并视图）
  people: (params) => request('/api/admin/people?' + buildQuery(params)),
  addPerson: (body) => request('/api/admin/people', jsonBody(body)),
  updatePerson: (key, body) =>
    request(`/api/admin/people/${encodeURIComponent(key)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    }),
  removePerson: (key) => request(`/api/admin/people/${encodeURIComponent(key)}`, { method: 'DELETE' }),
  /** 批量启停 / 删除：action = disable | enable | delete，keys 为学号 */
  batchPeople: (action, keys) => request('/api/admin/people/batch', jsonBody({ action, keys })),
  setPersonRole: (key, role) =>
    request(`/api/admin/people/${encodeURIComponent(key)}/role`, jsonBody({ role })),

  // ------------------------------------------------------------ 公告（登录即可读，超级管理员可写）
  announcement: () => request('/api/announcement'),
  saveAnnouncement: (content) => request('/api/admin/announcement', jsonBody({ content })),

  // ------------------------------------------------------------ 管理者：信息库
  roster: (params) => request('/api/admin/roster?' + buildQuery(params)),
  addRoster: (body) => request('/api/admin/roster', jsonBody(body)),
  updateRoster: (id, body) =>
    request(`/api/admin/roster/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    }),
  removeRoster: (id) => request(`/api/admin/roster/${id}`, { method: 'DELETE' }),
  rosterSubjects: () => request('/api/admin/roster/subjects'),
  /** 给某个学生发新激活码（明文只返回一次） */
  rosterActivation: (id) => request(`/api/admin/roster/${id}/activation`, { method: 'POST' }),
  /** 给所有未激活学生批量发激活码 */
  rosterActivationBatch: () => request('/api/admin/roster/activation/batch', { method: 'POST' }),
  importRoster: (formData) => request('/api/admin/roster/import', { method: 'POST', body: formData }),

  // ------------------------------------------------------------ 管理者：科目库（独立于信息库）
  subjectsAdmin: (params) => request('/api/admin/subjects?' + buildQuery(params)),
  addSubject: (body) => request('/api/admin/subjects', jsonBody(body)),
  updateSubject: (id, body) =>
    request(`/api/admin/subjects/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    }),
  removeSubject: (id) => request(`/api/admin/subjects/${id}`, { method: 'DELETE' }),
  importSubjects: (formData) => request('/api/admin/subjects/import', { method: 'POST', body: formData })
}

/** 导出 xlsx：返回的是二进制流，不能走统一的 JSON 解析。 */
export async function exportBatch(formData) {
  const resp = await fetch('/api/search/batch/export', {
    method: 'POST',
    headers: authHeaders(),
    body: formData
  })
  if (!resp.ok) {
    let message = `导出失败（HTTP ${resp.status}）`
    try {
      const payload = await resp.json()
      if (payload?.message) message = payload.message
    } catch (e) {
      /* 非 JSON 响应，保留默认提示 */
    }
    throw new Error(message)
  }
  const disposition = resp.headers.get('Content-Disposition') || ''
  const match = /filename\*=UTF-8''([^;]+)/i.exec(disposition)
  const fileName = match ? decodeURIComponent(match[1]) : `批量检索结果_${Date.now()}.xlsx`
  return { blob: await resp.blob(), fileName }
}

/** 只导出命中行所在的那张工作表（多 sheet 的 xlsx 不会带上其他表）。 */
export async function exportSheet(assetId, sheetId, highlightRowId) {
  const query = highlightRowId ? `?highlightRowId=${highlightRowId}` : ''
  const resp = await fetch(`/api/tables/${assetId}/sheets/${sheetId}/export${query}`, {
    headers: authHeaders()
  })
  if (!resp.ok) {
    let message = `导出失败（HTTP ${resp.status}）`
    try {
      const payload = await resp.json()
      if (payload?.message) message = payload.message
    } catch (e) {
      /* 非 JSON 响应，保留默认提示 */
    }
    throw new Error(message)
  }
  const match = /filename\*=UTF-8''([^;]+)/i.exec(resp.headers.get('Content-Disposition') || '')
  const fileName = match ? decodeURIComponent(match[1]) : `表格_${sheetId}.xlsx`
  return { blob: await resp.blob(), fileName }
}

/** 下载信息库导入模板（xlsx 二进制） */
export async function downloadRosterTemplate() {
  const resp = await fetch('/api/admin/roster/template', { headers: authHeaders() })
  if (!resp.ok) throw new Error(`下载模板失败（HTTP ${resp.status}）`)
  const match = /filename\*=UTF-8''([^;]+)/i.exec(resp.headers.get('Content-Disposition') || '')
  return {
    blob: await resp.blob(),
    fileName: match ? decodeURIComponent(match[1]) : '人员信息库导入模板.xlsx'
  }
}

/** 下载科目库导入模板（xlsx 二进制） */
export async function downloadSubjectTemplate() {
  const resp = await fetch('/api/admin/subjects/template', { headers: authHeaders() })
  if (!resp.ok) throw new Error(`下载模板失败（HTTP ${resp.status}）`)
  const match = /filename\*=UTF-8''([^;]+)/i.exec(resp.headers.get('Content-Disposition') || '')
  return {
    blob: await resp.blob(),
    fileName: match ? decodeURIComponent(match[1]) : '科目库导入模板.xlsx'
  }
}

export function formatSize(bytes) {
  if (!bytes && bytes !== 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

export function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 16)
}
