<script setup lang="ts">
import { CircleAlert, FileText, LibraryBig, RefreshCw } from "@lucide/vue";

import type { KnowledgeDocumentCatalogItem } from "@/api/knowledge";

defineProps<{
  loading: boolean;
  failed: boolean;
  documents: KnowledgeDocumentCatalogItem[];
  selectedSource: string;
  notice: string;
  busy: boolean;
}>();

defineEmits<{
  refresh: [];
  select: [source: string];
}>();

const dateFormatter = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});
const numberFormatter = new Intl.NumberFormat("zh-CN");

function formatRegisteredAt(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateFormatter.format(date);
}

function formatContentLength(value: number): string {
  return `${numberFormatter.format(value)} 字符`;
}

function formatVersion(value: string): string {
  return value.length > 12 ? value.slice(0, 12) : value;
}
</script>

<template>
  <section
    class="catalog-panel"
    :class="{ 'has-selection': Boolean(selectedSource) }"
    aria-labelledby="catalog-title"
    aria-live="polite"
  >
    <header class="catalog-header">
      <div>
        <h2 id="catalog-title">资料目录</h2>
      </div>
      <div class="catalog-actions">
        <strong v-if="!loading && !failed">{{ documents.length }} 个来源</strong>
        <button
          type="button"
          :disabled="loading || busy"
          aria-label="刷新资料目录"
          title="刷新资料目录"
          @click="$emit('refresh')"
        >
          <RefreshCw :class="{ 'is-loading': loading }" :size="17" aria-hidden="true" />
          <span>刷新</span>
        </button>
      </div>
    </header>

    <p v-if="notice" class="catalog-notice" role="status">{{ notice }}</p>

    <div v-if="loading && !documents.length" class="catalog-skeleton" aria-hidden="true">
      <span></span>
      <span></span>
      <span></span>
    </div>

    <div v-else-if="failed" class="catalog-empty">
      <CircleAlert :size="28" aria-hidden="true" />
      <div>
        <h3>目录暂时无法读取</h3>
        <p>检查服务状态后重试，检索与问答的既有结果不会受影响。</p>
        <button type="button" :disabled="loading || busy" @click="$emit('refresh')">
          <RefreshCw :size="17" aria-hidden="true" />
          <span>重新读取</span>
        </button>
      </div>
    </div>

    <ol v-else-if="documents.length" class="catalog-list">
      <li
        v-for="document in documents"
        :key="document.source"
        :class="{ 'is-selected': selectedSource === document.source }"
      >
        <button
          class="detail-button"
          :data-library-source="document.source"
          type="button"
          :aria-label="`查看资料详情：${document.source}`"
          :title="`${document.source} · ${formatVersion(document.version)}`"
          :aria-pressed="selectedSource === document.source"
          :disabled="busy"
          @click="$emit('select', document.source)"
        >
          <FileText :size="17" aria-hidden="true" />
          <span class="source-identity"><strong>{{ document.source.split('/').pop() }}</strong><small>{{ document.source.includes('/') ? document.source.slice(0, document.source.lastIndexOf('/')) : formatContentLength(document.contentLength) }}</small><small class="source-meta">{{ formatRegisteredAt(document.registeredAt) }} · {{ formatContentLength(document.contentLength) }}</small></span>
        </button>
      </li>
    </ol>

    <div v-else class="catalog-empty">
      <LibraryBig :size="28" aria-hidden="true" />
      <div>
        <h3>尚未登记资料</h3>
        <p>从资料库导入 Markdown 后，逻辑来源和当前版本会显示在这里。</p>
      </div>
    </div>

  </section>
</template>

<style scoped lang="scss">
.catalog-panel { display: flex; flex-direction: column; min-width: 0; }
.catalog-header, .catalog-actions { display: flex; align-items: center; justify-content: space-between; gap: var(--space-xs); }
.catalog-header { padding-bottom: var(--space-md); border-bottom: 1px solid var(--color-rule); }
.catalog-header h2 { margin: 0; font-size: var(--text-sm); font-weight: 600; }
.catalog-actions strong { color: var(--color-muted); font-size: var(--text-xs); font-weight: 400; white-space: nowrap; }
.catalog-actions button { display: grid; place-items: center; width: 2rem; height: 2rem; border: 0; border-radius: var(--radius-control); background: transparent; color: var(--color-muted); }
.catalog-actions button span { display: none; }
.catalog-list { list-style: none; margin: var(--space-xs) 0 0; padding: 0; max-height: calc(100dvh - 18rem); overflow-y: auto; }
.catalog-list li + li { margin-top: var(--space-2xs); }
.detail-button { display: flex; align-items: flex-start; gap: var(--space-sm); width: 100%; padding: var(--space-sm); border: 1px solid transparent; border-radius: var(--radius-control); color: var(--color-muted); background: transparent; text-align: left; transition: background-color 180ms var(--ease-out), border-color 180ms var(--ease-out); }
.detail-button > svg { flex: 0 0 auto; margin-top: var(--space-2xs); }
.source-identity { display: grid; gap: var(--space-2xs); min-width: 0; }
.source-identity strong { color: var(--color-ink-2); font-size: var(--text-sm); font-weight: 500; overflow-wrap: anywhere; }
.source-identity small { color: var(--color-muted); font-size: var(--text-xs); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.source-meta { display: none; }
.detail-button[aria-pressed="true"] { background: var(--color-accent-soft); border-color: var(--color-info-rule); color: var(--color-accent); }
.detail-button[aria-pressed="true"] strong { color: var(--color-accent-strong); font-weight: 600; }
.catalog-empty { display: flex; gap: var(--space-sm); padding-block: var(--space-xl); }
.catalog-empty > svg { flex: 0 0 auto; color: var(--color-muted); }
.catalog-empty h3 { margin: 0; font-size: var(--text-sm); }
.catalog-empty p { color: var(--color-muted); font-size: var(--text-xs); }
.catalog-empty button { display: inline-flex; gap: var(--space-xs); align-items: center; padding: var(--space-xs); border: 1px solid var(--color-rule); border-radius: var(--radius-control); background: var(--color-surface); font-size: var(--text-xs); }
.catalog-notice { padding: var(--space-sm); color: var(--color-success); background: var(--color-success-soft); font-size: var(--text-xs); overflow-wrap: anywhere; }
.catalog-skeleton { display: grid; gap: var(--space-sm); padding-block: var(--space-md); }
.catalog-skeleton span { height: 4rem; border-radius: var(--radius-control); background: var(--color-paper-3); animation: skeleton-pulse 1s ease-in-out infinite alternate; }
.is-loading { animation: loading-spin 800ms linear infinite; }
@keyframes skeleton-pulse { to { opacity: .45; } }
@keyframes loading-spin { to { transform: rotate(360deg); } }
@media (max-width: 58rem) { .catalog-list { max-height: none; } .catalog-actions button { width: 2.75rem; height: 2.75rem; } .source-meta { display: block; } .detail-button { min-height: 4rem; } }
@media (hover: hover) and (pointer: fine) { .detail-button:hover { background: var(--color-paper-3); } .detail-button[aria-pressed="true"]:hover { background: var(--color-accent-soft); } }
@media (prefers-reduced-motion: reduce) { .catalog-skeleton span, .is-loading { animation: none; } .detail-button { transition: none; } }
</style>
