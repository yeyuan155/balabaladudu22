export function escapeHtml(text) {
  return String(text ?? '').replace(/[&<>"']/g, (c) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;'
  }[c]))
}

function escapeRegExp(text) {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/** 把关键词包成 <mark>，输入已转义，可安全用于 v-html。 */
export function highlight(text, keywords = []) {
  let html = escapeHtml(text)
  keywords.filter(Boolean).forEach((kw) => {
    const re = new RegExp(escapeRegExp(kw), 'gi')
    html = html.replace(re, (m) => `<mark>${m}</mark>`)
  })
  return html
}
