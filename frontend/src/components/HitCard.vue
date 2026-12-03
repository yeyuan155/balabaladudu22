<script setup>
import { computed, ref } from 'vue'
import { api, exportSheet } from '../api'
import { saveBlob } from '../utils/download'
import { highlight } from '../utils/highlight'

const props = defineProps({
  hit: { type: Object, required: true },
  columns: { type: Array, default: () => [] },
  keywords: { type: Array, default: () => [] },
  showExport: { type: Boolean, default: true },
  /** 给「用 WPS 打开」：管理者开整张表，使用者开只含这一张小表的副本 */
  allowOpen: { type: Boolean, default: false },
  /** true = 只打开这一行所在的小表（使用者），false = 打开整张工作表（管理者） */
  openAsBlock: { type: Boolean, default: false }
})

const busy = ref(false)
const opening = ref(false)
const error = ref('')
const notice = ref('')

/** 这一行命中的列下标（列名 → 列序，同名表头取第一个） */
const hitColumnIndexes = computed(() => {
  const all = props.columns || []
  const list = []
  for (const name of props.hit.hitColumns || []) {
    const index = all.indexOf(name)
    if (index >= 0 && !list.includes(index)) list.push(index)
  }
  return list
})

async function exportTable() {
  busy.value = true
  error.value = ''
  try {
    const { blob, fileName } = await exportSheet(props.hit.assetId, props.hit.sheetId, props.hit.rowId)
    saveBlob(blob, fileName)
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}

async function openInWps() {
  opening.value = true
  error.value = ''
  notice.value = ''
  try {
    if (props.openAsBlock) {
      // 使用者：只把这一行所在的小表做成新工作簿，同表里的其它卷子不会出现在里面
      const result = await api.openBlock({
        assetId: props.hit.assetId,
        sheetId: props.hit.sheetId,
        rowNo: props.hit.rowNo,
        focusRow: props.hit.rowNo,
        keywords: props.keywords || []
      })
      notice.value = result.launched
        ? `已用本机程序打开「${result.fileName}」——${result.note}`
        : `已生成小表副本，但没能自动拉起程序；路径：${result.path}`
      return
    }
    const cells = hitColumnIndexes.value.length
      ? `${props.hit.rowNo}:${hitColumnIndexes.value.join(',')}`
      : ''
    const result = await api.openTable(props.hit.assetId, props.hit.sheetId, {
      rows: [props.hit.rowNo],
      cells,
      focusRow: props.hit.rowNo
    })
    notice.value = result.launched
      ? `已用本机程序打开「${result.fileName}」，定位到第 ${props.hit.rowNo} 行`
      : `已生成高亮副本，但没能自动拉起程序；路径：${result.path}`
  } catch (e) {
    error.value = `用 WPS 打开失败：${e.message}`
  } finally {
    opening.value = false
  }
}
</script>

<template>
  <article class="hit panel">
    <header class="hit-head">
      <div class="hit-title">
        <span class="tag">{{ hit.assetName }}</span>
        <span class="muted">{{ hit.sheetName }}</span>
        <span class="muted">第 {{ hit.rowNo }} 行</span>
        <span v-if="hit.header" class="tag header-tag">表头命中</span>
      </div>
      <div class="hit-cols">
        <span v-if="hit.hitColumns.length" class="muted">命中列：</span>
        <span v-for="col in hit.hitColumns" :key="col" class="tag light">{{ col }}</span>
        <button v-if="showExport" class="btn text no-capture" :disabled="busy" @click="exportTable">
          <span v-if="busy" class="spinner"></span>
          <span v-else>导出该表</span>
        </button>
        <button v-if="allowOpen" class="btn text no-capture" :disabled="opening" @click="openInWps">
          <span v-if="opening" class="spinner"></span>
          <span v-else>用 WPS 打开</span>
        </button>
      </div>
    </header>
    <div class="hit-table">
      <table class="grid">
        <thead>
          <tr>
            <th class="no">#</th>
            <th v-for="(col, i) in columns" :key="i">{{ col }}</th>
          </tr>
        </thead>
        <tbody>
          <tr>
            <td class="no">{{ hit.rowNo }}</td>
            <td v-for="(cell, i) in hit.cells" :key="i" v-html="highlight(cell, keywords)"></td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="notice" class="hit-notice">{{ notice }}</p>
    <p v-if="error" class="hit-error">{{ error }}</p>
  </article>
</template>

<style scoped>
.hit {
  overflow: hidden;
}

.hit-head {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--line);
  background: #fbfcfe;
  flex-wrap: wrap;
}

.hit-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.hit-cols {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  flex-wrap: wrap;
}

.tag.light {
  background: #f2f4f8;
  color: var(--ink-2);
}

.header-tag {
  background: #fff4e5;
  color: var(--warn);
}

.hit-table {
  overflow: auto;
  max-height: 360px;
}

.no {
  width: 56px;
  color: var(--ink-2);
  background: #fafbfc;
  white-space: nowrap;
}

.hit-error {
  margin: 0;
  padding: 6px 16px 10px;
  color: var(--danger);
  font-size: 12px;
}

.hit-notice {
  margin: 0;
  padding: 6px 16px 10px;
  color: var(--ok);
  font-size: 12px;
}
</style>
