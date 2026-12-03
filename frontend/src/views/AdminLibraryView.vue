<script setup>
import LibraryView from './LibraryView.vue'
import SubjectPanel from '../components/SubjectPanel.vue'
</script>

<template>
  <div class="stack">
    <LibraryView />
    <SubjectPanel />
  </div>
</template>

<style scoped>
.stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.page-tip {
  margin: 0;
}
</style>
