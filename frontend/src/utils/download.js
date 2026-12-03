/** 把 Blob 存成本地文件，统一处理 URL 释放。 */
export function saveBlob(blob, fileName) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = fileName
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

/** 从 Content-Disposition 里取文件名，取不到就用兜底名。 */
export function fileNameFrom(response, fallback) {
  const disposition = response.headers.get('Content-Disposition') || ''
  const match = /filename\*=UTF-8''([^;]+)/i.exec(disposition)
  return match ? decodeURIComponent(match[1]) : fallback
}
