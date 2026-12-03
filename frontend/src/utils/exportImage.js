import { saveBlob } from './download'

/**
 * 把检索结果画成一张长图（PNG），下载并自动复制到剪贴板。
 * 不依赖 DOM 截图：直接按结构化数据排版，中文字体、换行、关键词高亮都可控。
 *
 * payload = {
 *   title: '表格库检索结果',
 *   meta:  '3 个关键词 ｜ 累计命中 11 行 ｜ 98 ms ｜ 2026/11/25 14:49',
 *   blocks: [{ heading: '1  张伟', meta: '命中 5 行 / 4 张表', items: [{ meta: '文件 · 工作表 · 第N行', cells: '列名：值 ｜ …' }] }]
 * }
 */
const WIDTH = 1000
const PAD = 36
const FONT_FAMILY = '"Microsoft YaHei", "PingFang SC", "Hiragino Sans GB", sans-serif'

export async function exportResultImage(payload, fileName) {
  const measure = document.createElement('canvas')
  const ctx = measure.getContext('2d')
  const layout = buildLayout(ctx, payload)

  const canvas = document.createElement('canvas')
  const scale = 2
  canvas.width = WIDTH * scale
  canvas.height = Math.max(200, layout.height) * scale
  const paint = canvas.getContext('2d')
  paint.scale(scale, scale)
  paint.fillStyle = '#ffffff'
  paint.fillRect(0, 0, WIDTH, canvas.height / scale)
  paint.textBaseline = 'top'
  layout.draw(paint)

  const blob = await new Promise((resolve, reject) => {
    canvas.toBlob((value) => (value ? resolve(value) : reject(new Error('生成图片失败'))), 'image/png')
  })
  saveBlob(blob, fileName)

  let copied = false
  try {
    if (navigator.clipboard?.write && window.ClipboardItem) {
      await navigator.clipboard.write([new ClipboardItem({ 'image/png': blob })])
      copied = true
    }
  } catch (e) {
    copied = false
  }
  return { blob, copied, width: canvas.width, height: canvas.height }
}

function buildLayout(ctx, payload) {
  const inner = WIDTH - PAD * 2
  let y = PAD
  const commands = []

  const pushText = (text, opts) => {
    commands.push({ kind: 'text', text, y, ...opts })
    y += opts.height
  }

  // 顶部：标题 + 概要（概要不是必填）
  const titleText = payload.title || '检索结果'
  ctx.font = `bold 22px ${FONT_FAMILY}`
  pushText(titleText, { font: `bold 22px ${FONT_FAMILY}`, size: 22, color: '#1f2329', height: 34, maxWidth: inner })
  if (payload.meta) {
    ctx.font = `13px ${FONT_FAMILY}`
    for (const line of wrap(ctx, payload.meta, inner)) {
      pushText(line, { font: `13px ${FONT_FAMILY}`, size: 13, color: '#5b6472', height: 20, maxWidth: inner })
    }
  }
  y += 12
  commands.push({ kind: 'line', y })
  y += 14

  const keywords = payload.keywords || []

  for (const block of payload.blocks || []) {
    const blockKeywords = block.keywords?.length ? block.keywords : keywords
    ctx.font = `bold 16px ${FONT_FAMILY}`
    for (const line of wrap(ctx, block.heading, inner)) {
      pushText(line, { font: `bold 16px ${FONT_FAMILY}`, size: 16, color: '#1f2329', height: 24, maxWidth: inner })
    }
    if (block.meta) {
      ctx.font = `12px ${FONT_FAMILY}`
      for (const line of wrap(ctx, block.meta, inner)) {
        pushText(line, { font: `12px ${FONT_FAMILY}`, size: 12, color: '#8a93a3', height: 19, maxWidth: inner })
      }
    }
    y += 4

    if (!block.items?.length) {
      pushText('没有命中', { font: `13px ${FONT_FAMILY}`, size: 13, color: '#8a93a3', height: 22, maxWidth: inner })
    }

    for (const item of block.items || []) {
      ctx.font = `12px ${FONT_FAMILY}`
      for (const line of wrap(ctx, item.meta, inner)) {
        pushText(line, { font: `12px ${FONT_FAMILY}`, size: 12, color: '#5b6472', height: 19, maxWidth: inner })
      }
      ctx.font = `13px ${FONT_FAMILY}`
      for (const line of wrap(ctx, item.cells, inner)) {
        pushText(line, {
          font: `13px ${FONT_FAMILY}`, size: 13, color: '#1f2329', height: 22, maxWidth: inner,
          highlight: blockKeywords
        })
      }
      y += 8
      commands.push({ kind: 'line', y, faint: true })
      y += 12
    }
    y += 10
  }

  const height = y + PAD - 20

  const draw = (paintCtx) => {
    for (const cmd of commands) {
      if (cmd.kind === 'line') {
        paintCtx.strokeStyle = cmd.faint ? '#eeeef2' : '#dfe3ea'
        paintCtx.lineWidth = 1
        paintCtx.beginPath()
        paintCtx.moveTo(PAD, cmd.y + 0.5)
        paintCtx.lineTo(WIDTH - PAD, cmd.y + 0.5)
        paintCtx.stroke()
        continue
      }
      paintCtx.font = cmd.font
      paintCtx.fillStyle = cmd.color
      if (cmd.highlight?.length) {
        drawHighlighted(paintCtx, cmd.text, PAD, cmd.y, cmd.highlight)
      } else {
        paintCtx.fillText(cmd.text, PAD, cmd.y)
      }
    }
  }
  return { height, draw }
}

/** 逐字符测量换行，中英文混排都能正确断行。 */
function wrap(ctx, text, maxWidth) {
  const value = String(text ?? '')
  if (!value) return ['']
  const lines = []
  let current = ''
  for (const char of Array.from(value)) {
    const next = current + char
    if (ctx.measureText(next).width > maxWidth && current) {
      lines.push(current)
      current = char
    } else {
      current = next
    }
  }
  if (current) lines.push(current)
  return lines
}

/** 关键词命中处铺一层黄底，再画文字。 */
function drawHighlighted(ctx, text, x, y, keywords) {
  const lower = text.toLowerCase()
  const ranges = []
  for (const keyword of keywords) {
    if (!keyword) continue
    const kw = String(keyword).toLowerCase()
    let from = 0
    while (kw && from < lower.length) {
      const idx = lower.indexOf(kw, from)
      if (idx < 0) break
      ranges.push([idx, idx + kw.length])
      from = idx + kw.length
    }
  }
  if (!ranges.length) {
    ctx.fillText(text, x, y)
    return
  }
  ranges.sort((a, b) => a[0] - b[0])
  const merged = []
  for (const range of ranges) {
    const last = merged[merged.length - 1]
    if (last && range[0] <= last[1]) {
      last[1] = Math.max(last[1], range[1])
    } else {
      merged.push([...range])
    }
  }
  const prefixWidth = (end) => ctx.measureText(text.slice(0, end)).width
  const lineHeight = parseInt(ctx.font, 10) + 6 || 19
  for (const [start, end] of merged) {
    const left = x + prefixWidth(start)
    const width = prefixWidth(end) - prefixWidth(start)
    ctx.fillStyle = '#fff1a8'
    ctx.fillRect(left - 1, y - 2, width + 2, lineHeight)
  }
  ctx.fillStyle = '#1f2329'
  ctx.fillText(text, x, y)
}
