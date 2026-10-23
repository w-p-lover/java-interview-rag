<script setup lang="ts">
import { computed } from "vue";
import { BookOpenText, CircleAlert, Search } from "@lucide/vue";

import type {
  KnowledgeDocumentOutline,
  KnowledgeDocumentOutlineNode,
} from "@/api/knowledge";

const props = defineProps<{
  outline: KnowledgeDocumentOutline | null;
  disabled: boolean;
}>();

const emit = defineEmits<{
  search: [query: string];
}>();

interface OutlineRow {
  key: string;
  node: KnowledgeDocumentOutlineNode;
  depth: number;
  query: string;
}

const rows = computed(() => {
  if (!props.outline) {
    return [];
  }
  const flattened: OutlineRow[] = [];
  const append = (nodes: KnowledgeDocumentOutlineNode[], depth: number,
    parentKey: string, parentTitles: string[]): void => {
    nodes.forEach((node, index) => {
      const key = `${parentKey}.${index}`;
      const titles = [...parentTitles, node.title];
      flattened.push({ key, node, depth, query: titles.join(" ") });
      append(node.children, depth + 1, key, titles);
    });
  };
  append(props.outline.roots, 0, "root", []);
  return flattened;
});

function formatChunkRange(node: KnowledgeDocumentOutlineNode): string {
  if (node.firstChunkOrder === null || node.directChunkCount === 0) {
    return "无直属切片";
  }
  const first = node.firstChunkOrder + 1;
  const last = first + node.directChunkCount - 1;
  return first === last ? `Chunk ${first}` : `Chunk ${first}-${last}`;
}
</script>

<template>
  <section class="outline" aria-labelledby="knowledge-outline-title">
    <header class="outline-header">
      <div>
        <BookOpenText :size="18" aria-hidden="true" />
        <h3 id="knowledge-outline-title">当前版本章节</h3>
      </div>
      <span v-if="outline">
        {{ outline.headingCount }} 个标题 · {{ outline.chunkCount }} 个 Chunk
      </span>
    </header>

    <div v-if="!outline" class="outline-empty">
      <CircleAlert :size="20" aria-hidden="true" />
      <div>
        <strong>章节目录待重建</strong>
        <p>该版本登记早于章节目录功能。请在「资料维护」中重新选择当前原文件完成重建。</p>
      </div>
    </div>

    <ol v-else-if="rows.length" class="outline-tree">
      <li v-for="row in rows" :key="row.key" class="outline-row" :style="{ '--outline-depth': Math.min(row.depth, 3) }">
        <button class="outline-item" type="button" :aria-label="`按标题路径查资料：${row.query}`"
          :title="`按标题路径查资料：${row.query}`" :disabled="disabled" @click="emit('search', row.query)">
          <span class="outline-level">H{{ row.node.level }}</span>
          <span class="outline-copy"><strong class="outline-title">{{ row.node.title }}</strong><span class="outline-chunks">{{ formatChunkRange(row.node) }}</span></span>
          <Search class="outline-action" :size="16" aria-hidden="true" />
        </button>
      </li>
    </ol>

    <p v-else class="outline-empty-text">当前版本没有 Markdown 标题。</p>
  </section>
</template>

<style scoped lang="scss">
.outline { display: grid; min-width: 0; gap: 12px; }
.outline-header, .outline-header > div { display: flex; align-items: center; gap: 8px; }
.outline-header { justify-content: space-between; flex-wrap: wrap; gap: 8px 16px; }
.outline-header > div { color: var(--color-ink-2); }
.outline-header h3 { margin: 0; color: var(--color-ink); font-size: var(--text-sm); font-weight: 600; }
.outline-header > span { color: var(--color-muted); font-size: var(--text-xs); }
.outline-tree { min-width: 0; margin: 0; padding: 0; list-style: none; }
.outline-row { min-width: 0; }
.outline-row + .outline-row { border-top: 1px solid var(--color-rule); }
.outline-item { display: grid; grid-template-columns: 28px minmax(0, 1fr) 16px; align-items: center; gap: 12px; width: 100%; min-height: 64px; padding: 12px 10px 12px calc(10px + var(--outline-depth) * 12px); border: 0; border-radius: 6px; background: transparent; color: var(--color-ink-2); text-align: left; transition: background-color 180ms var(--ease-out); }
.outline-level { color: var(--color-muted); font: 12px var(--font-mono); }
.outline-copy { display: grid; min-width: 0; gap: 4px; }
.outline-title { font-size: var(--text-sm); font-weight: 500; line-height: 1.5; overflow-wrap: anywhere; }
.outline-chunks { color: var(--color-muted); font: 12px var(--font-mono); }
.outline-action { color: var(--color-muted); }
.outline-empty { display: flex; align-items: flex-start; gap: 12px; padding: 16px; border: 1px solid var(--color-warning-rule); border-radius: var(--radius-control); color: var(--color-warning); background: var(--color-warning-soft); }
.outline-empty > svg { flex-shrink: 0; }
.outline-empty > div { display: grid; gap: 4px; }
.outline-empty strong { color: var(--color-ink); font-size: var(--text-sm); }
.outline-empty p, .outline-empty-text { margin: 0; color: var(--color-ink-2); font-size: var(--text-sm); line-height: 1.55; }
@media (hover: hover) and (pointer: fine) { .outline-item:hover:not(:disabled) { background: var(--color-paper-2); } .outline-item:hover:not(:disabled) .outline-action { color: var(--color-ink); } }
@media (prefers-reduced-motion: reduce) { .outline-item { transition: none; } }
</style>
