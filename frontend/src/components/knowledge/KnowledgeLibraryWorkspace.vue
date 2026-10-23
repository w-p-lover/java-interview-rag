<script setup lang="ts">
import { nextTick } from "vue";
import { BookOpen, Plus } from "@lucide/vue";
import KnowledgeCatalogPanel from "@/components/knowledge/KnowledgeCatalogPanel.vue";
import KnowledgeDocumentDetailPanel from "@/components/knowledge/KnowledgeDocumentDetailPanel.vue";
import { useKnowledgeCatalog } from "@/composables/useKnowledgeCatalog";

defineProps<{ allowImport?: boolean }>();
defineEmits<{ search: [query: string]; import: [] }>();
const {
  result, loading, error, selectedSource, details, detailsLoading, detailsError,
  deleting, deleteError, rebuilding, rebuildError, notice, consistency,
  consistencyLoading, consistencyError, refresh, selectDocument, closeDetails,
  retryDetails, inspectSelectedDocumentConsistency, deleteSelectedDocument,
  rebuildSelectedDocument, rollbackSelectedDocument, repairSelectedDocumentIndex,
} = useKnowledgeCatalog();
function focusReader(): void {
  if (window.matchMedia("(max-width: 58rem)").matches && selectedSource.value) {
    document.getElementById("document-detail-title")?.focus({ preventScroll: true });
  }
}
async function returnToCatalog(): Promise<void> {
  const source = selectedSource.value;
  closeDetails();
  await nextTick();
  Array.from(document.querySelectorAll<HTMLButtonElement>("[data-library-source]"))
    .find(button => button.dataset.librarySource === source)?.focus({ preventScroll: true });
}
defineExpose({ refresh });
</script>

<template>
  <section v-if="!loading && !error && !result?.documents.length" class="library-welcome">
    <div class="document-scene" aria-hidden="true"><BookOpen :size="26" /></div>
    <h2>尚未登记资料</h2>
    <button v-if="allowImport" type="button" class="library-import shimmer-action" @click="$emit('import')"><Plus :size="17" aria-hidden="true" />导入知识资料</button>
    <RouterLink v-else to="/" class="library-import">前往导入资料</RouterLink>
  </section>
  <section v-else class="library-workspace" :class="{ 'has-selection': selectedSource }" aria-label="资料浏览工作区">
    <div class="library-index">
      <KnowledgeCatalogPanel :loading="loading" :failed="Boolean(error)" :documents="result?.documents ?? []"
        :selected-source="selectedSource" :notice="notice" :busy="deleting || rebuilding"
        @refresh="refresh" @select="selectDocument" />
      <p v-if="error" class="library-error" role="alert">{{ error }}</p>
    </div>
    <div class="library-reader">
      <Transition name="reader" mode="out-in" @after-enter="focusReader">
        <KnowledgeDocumentDetailPanel v-if="selectedSource" :key="selectedSource" :source="selectedSource"
          :details="details" :loading="detailsLoading" :error="detailsError" :deleting="deleting" :delete-error="deleteError"
          :rebuilding="rebuilding" :rebuild-error="rebuildError" :consistency="consistency"
          :consistency-loading="consistencyLoading" :consistency-error="consistencyError"
          @close="returnToCatalog" @retry="retryDetails" @retire="deleteSelectedDocument" @rebuild="rebuildSelectedDocument"
          @rollback="rollbackSelectedDocument" @repair="repairSelectedDocumentIndex"
          @inspect-consistency="inspectSelectedDocumentConsistency" @search="$emit('search', $event)" />
        <div v-else class="reader-placeholder">
          <BookOpen :size="36" aria-hidden="true" /><h2>选择资料查看详情</h2>
        </div>
      </Transition>
    </div>
  </section>
</template>

<style scoped>
.library-workspace { display: grid; grid-template-columns: 19rem minmax(0, 1fr); min-height: min(40rem, calc(100dvh - 12rem)); border: 1px solid var(--color-rule); border-radius: var(--radius-surface); background: var(--color-surface); overflow: clip; }
.library-index { min-width: 0; padding: var(--space-md); border-right: 1px solid var(--color-rule); background: var(--color-paper); }
.library-reader { min-width: 0; padding: var(--space-lg); }
.library-reader :deep(.detail-panel) { border: 0; padding: 0; }
.library-error { font-size: var(--text-xs); color: var(--color-error); overflow-wrap: anywhere; }
.reader-placeholder, .library-welcome { display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; }
.reader-placeholder { min-height: 28rem; gap: var(--space-md); color: var(--color-faint); }
.reader-placeholder h2 { color: var(--color-ink-2); font-size: var(--text-md); font-weight: 500; }
.reader-placeholder h2, .reader-placeholder p, .library-welcome h2, .library-welcome p { margin: 0; }
.reader-placeholder p { font-size: var(--text-sm); }
.library-welcome { min-height: 31rem; padding: var(--space-2xl) var(--space-lg); border: 1px solid var(--color-rule); border-radius: var(--radius-surface); background: var(--color-surface); }
.library-welcome h2 { margin-top: var(--space-xl); font-size: var(--text-lg); font-weight: 600; }
.library-welcome p { margin-top: var(--space-sm); color: var(--color-muted); }
.library-import { display: inline-flex; align-items: center; gap: var(--space-xs); min-height: 2.75rem; margin-top: var(--space-lg); padding: var(--space-sm) var(--space-lg); border: 0; border-radius: var(--radius-control); color: var(--color-accent-ink); background: var(--color-accent); text-decoration: none; font-weight: 600; }
.document-scene { position: relative; width: 10rem; height: 9rem; }
.reader-enter-from { opacity: 0; transform: translateX(6px); }
.reader-leave-to { opacity: 0; }
@media (max-width: 58rem) {
  .library-workspace { grid-template-columns: minmax(0, 1fr); }
  .library-index { border-right: 0; }
  .library-reader { display: none; }
  .has-selection .library-reader { display: block; }
  .has-selection .library-index { display: none; }
  .library-welcome h2 { font-size: var(--text-lg); }
}
@media (prefers-reduced-motion: reduce) {  .reader-enter-from { transform: none; } }
.library-welcome { min-height: 280px; padding: 40px 24px; border-color: var(--color-rule); background: #fdfdfe; }
.document-scene { display: grid; place-items: center; width: 54px; height: 54px; border: 1px solid #e6e0ef; border-radius: 12px; background: #f1edf8; color: #8a68cb; }
.library-welcome h2 { margin-top: 18px; font-size: 14px; }
.library-import { min-height: 36px; margin-top: 20px; padding: 8px 14px; font-size: 12px; font-weight: 500; }
.library-workspace { grid-template-columns: 256px minmax(0, 1fr); min-height: 360px; }
.library-index { background: #fafbfc; padding: 16px; }
.library-reader { padding: 24px; }
.reader-placeholder { min-height: 280px; }
.reader-placeholder > svg { color: #8a68cb; }
.reader-placeholder h2 { font-size: 14px; }
@media (max-width: 58rem) { .library-workspace { grid-template-columns: 1fr; } }
</style>
