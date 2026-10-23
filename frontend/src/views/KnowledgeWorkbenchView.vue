<script setup lang="ts">
import { onBeforeUnmount, onMounted, shallowRef, useTemplateRef } from "vue";
import { Plus, History, ArrowUpRight, FolderOpen, FileSearch } from "@lucide/vue";
import { useRouter } from "vue-router";

import { cancelKnowledgeDocumentTask, getKnowledgeDocumentTask, getRecentKnowledgeDocumentTasks, submitKnowledgeDocumentTask, type KnowledgeDocumentTaskResponse, type MarkdownImportResponse } from "@/api/knowledge";
import { resolveApiError } from "@/api/request";
import ChunkLedger from "@/components/ChunkLedger.vue";
import ImportPanel from "@/components/ImportPanel.vue";
import KnowledgeLibraryWorkspace from "@/components/knowledge/KnowledgeLibraryWorkspace.vue";
import WorkspaceDrawer from "@/components/WorkspaceDrawer.vue";
import KnowledgeDocumentTaskPanel from "@/components/KnowledgeDocumentTaskPanel.vue";

type WorkbenchState = "idle" | "loading" | "success" | "duplicate" | "error";

interface ImportPayload {
  file: File;
  source: string;
}

const router = useRouter();
const importOpen = shallowRef(false);
const library = useTemplateRef<InstanceType<typeof KnowledgeLibraryWorkspace>>("library");
function moveSpotlight(event: PointerEvent): void {
  if (event.pointerType !== "mouse" || window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
  const target = event.currentTarget as HTMLElement;
  const bounds = target.getBoundingClientRect();
  target.style.setProperty("--spot-x", `${event.clientX - bounds.left}px`);
  target.style.setProperty("--spot-y", `${event.clientY - bounds.top}px`);
}
function searchLibrary(query: string): void {
  void router.push({ path: "/answer", query: { mode: "search", q: query } });
}

const state = shallowRef<WorkbenchState>("idle");
const result = shallowRef<MarkdownImportResponse | null>(null);
const error = shallowRef("");
const historyError = shallowRef("");
const task = shallowRef<KnowledgeDocumentTaskResponse | null>(null);
const recentTasks = shallowRef<KnowledgeDocumentTaskResponse[]>([]);
let pollTimer: number | undefined;
let pollCount = 0;

function clearTaskPolling(): void {
  if (pollTimer !== undefined) {
    window.clearTimeout(pollTimer);
    pollTimer = undefined;
  }
}

function updateRecentTask(updated: KnowledgeDocumentTaskResponse): void {
  recentTasks.value = [updated, ...recentTasks.value.filter((item) => item.taskId !== updated.taskId)].slice(0, 8);
}

function applyTerminalTask(updated: KnowledgeDocumentTaskResponse): void {
  if (updated.status === "SUCCEEDED") {
    void library.value?.refresh();
    state.value = updated.imported ? "success" : "duplicate";
    result.value = {
      source: updated.source,
      version: updated.version || "",
      imported: updated.imported,
      chunkCount: updated.chunkCount,
      chunks: [],
      format: updated.format || "MARKDOWN",
      pageCount: null,
      pagesNeedingOcr: [],
      warnings: [],
    };
    return;
  }
  result.value = null;
  state.value = "error";
}

async function pollTask(taskId: string): Promise<void> {
  clearTaskPolling();
  try {
    task.value = await getKnowledgeDocumentTask(taskId);
    updateRecentTask(task.value);
    if (task.value.status === "SUCCEEDED") {
      applyTerminalTask(task.value);
      return;
    }
    if (task.value.status === "FAILED" || task.value.status === "CANCELLED") {
      applyTerminalTask(task.value);
      return;
    }
    if (++pollCount >= 30) {
      error.value = "任务状态长时间未完成，请稍后刷新资料目录确认结果。";
      return;
    }
    pollTimer = window.setTimeout(() => void pollTask(taskId), Math.min(500 + pollCount * 100, 1500));
  } catch (requestError) {
    error.value = resolveApiError(requestError, "读取资料任务状态失败");
    pollTimer = window.setTimeout(() => void pollTask(taskId), 1500);
  }
}

async function loadRecentTasks(): Promise<void> {
  historyError.value = "";
  try {
    recentTasks.value = await getRecentKnowledgeDocumentTasks();
    const latest = recentTasks.value[0];
    if (latest) {
      task.value = latest;
      if (latest.status === "QUEUED" || latest.status === "RUNNING") {
        state.value = "loading";
        pollCount = 0;
        await pollTask(latest.taskId);
      } else {
        applyTerminalTask(latest);
      }
    }
  } catch (requestError) {
    historyError.value = resolveApiError(requestError, "读取资料任务历史失败");
  }
}

async function selectRecentTask(selected: KnowledgeDocumentTaskResponse): Promise<void> {
  task.value = selected;
  error.value = "";
  pollCount = 0;
  if (selected.status === "QUEUED" || selected.status === "RUNNING") {
    state.value = "loading";
    await pollTask(selected.taskId);
  } else {
    applyTerminalTask(selected);
  }
}

async function cancelTask(): Promise<void> {
  if (!task.value || task.value.status !== "QUEUED") return;
  clearTaskPolling();
  try {
    task.value = await cancelKnowledgeDocumentTask(task.value.taskId);
    updateRecentTask(task.value);
    applyTerminalTask(task.value);
  } catch (requestError) {
    error.value = resolveApiError(requestError, "取消资料任务失败");
    pollTimer = window.setTimeout(() => void pollTask(task.value?.taskId || ""), 500);
  }
}

async function handleImport(payload: ImportPayload): Promise<void> {
  state.value = "loading";
  error.value = "";
  result.value = null;

  try {
    task.value = null;
    pollCount = 0;
    const submitted = await submitKnowledgeDocumentTask(payload.file, payload.source, "IMPORT");
    const submittedTask = await getKnowledgeDocumentTask(submitted.taskId);
    updateRecentTask(submittedTask);
    await pollTask(submitted.taskId);
  } catch (requestError) {
    error.value = resolveApiError(requestError, "导入失败");
    state.value = "error";
  }
}

function resetImportState(): void {
  if (state.value === "loading") {
    return;
  }
  state.value = "idle";
  error.value = "";
  result.value = null;
  task.value = null;
  clearTaskPolling();
}

onBeforeUnmount(clearTaskPolling);
onMounted(() => void loadRecentTasks());
</script>

<template>
  <main id="main-content" class="workspace" tabindex="-1">
    <header class="page-heading">
      <div class="page-title"><h1>资料库</h1></div>
      <button id="import-workbench" class="import-action shimmer-action" type="button" @click="importOpen = true"><Plus :size="17" aria-hidden="true" />导入资料</button>
    </header>
    <div class="library-toolbar">
      <div class="current-view"><FolderOpen :size="22" aria-hidden="true" /><span>全部资料</span></div>
      <RouterLink to="/answer?mode=search" @pointermove="moveSpotlight"><FileSearch :size="22" aria-hidden="true" /><span>查找原文</span><ArrowUpRight :size="15" aria-hidden="true" /></RouterLink>
      <button id="import-result" @pointermove="moveSpotlight" type="button" @click="importOpen = true"><History :size="22" aria-hidden="true" /><span>导入任务</span><span v-if="recentTasks.length">{{ recentTasks.length }}</span></button>
    </div>
    <KnowledgeLibraryWorkspace ref="library" allow-import @import="importOpen = true" @search="searchLibrary" />
    <WorkspaceDrawer :open="importOpen" title="导入资料" @close="importOpen = false">
      <ImportPanel :busy="state === 'loading'" :error="error" :status="state" @reset="resetImportState" @submit="handleImport" />
      <div class="import-outcome" aria-label="导入结果">
        <p v-if="historyError" class="history-error" role="alert">{{ historyError }}</p>
        <details v-if="recentTasks.length" class="task-history">
          <summary>最近资料任务 · {{ recentTasks.length }}</summary>
          <button v-for="item in recentTasks" :key="item.taskId" type="button" class="task-history-item" :class="{ 'is-selected': task?.taskId === item.taskId }" @click="selectRecentTask(item)">
            <span>{{ item.operation === "IMPORT" ? "导入" : "重建" }} · {{ item.source }}</span><b>{{ item.status === "QUEUED" ? "排队中" : item.status === "RUNNING" ? "处理中" : item.status === "SUCCEEDED" ? "已完成" : item.status === "CANCELLED" ? "已取消" : "失败" }}</b>
          </button>
        </details>
        <KnowledgeDocumentTaskPanel :task="task" :error="error" @cancel="cancelTask" />
        <ChunkLedger v-if="state !== 'idle' || result" :result="result" :state="state" />
      </div>
    </WorkspaceDrawer>
  </main>
</template>

<style scoped lang="scss">

.page-heading { display: flex; align-items: center; justify-content: space-between; gap: var(--space-md); margin-bottom: var(--space-xl); }
.page-title { display: flex; align-items: center; gap: var(--space-md); }
.page-title h1 { margin: 0; font-size: var(--text-2xl); font-weight: 650; }
.page-title > span { border-left: 1px solid var(--color-rule); padding-left: var(--space-md); color: var(--color-muted); font-size: var(--text-xs); }
.import-action { display: inline-flex; align-items: center; justify-content: center; gap: var(--space-xs); min-height: 2.5rem; padding: var(--space-xs) var(--space-md); border: 0; border-radius: var(--radius-control); color: var(--color-accent-ink); background: var(--color-accent); font-weight: 600; white-space: nowrap; }
.import-outcome { margin-top: var(--space-xl); }
.history-error { color: var(--color-error); font-size: var(--text-sm); }
.task-history { margin-bottom: var(--space-lg); }
.task-history summary { cursor: pointer; font-weight: 600; padding-bottom: var(--space-sm); }
.task-history-item { display: flex; justify-content: space-between; align-items: center; gap: var(--space-sm); width: 100%; min-width: 0; min-height: 2.75rem; padding: var(--space-xs); border: 0; border-top: 1px solid var(--color-rule); background: transparent; text-align: left; font-size: var(--text-xs); }
.task-history-item span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.task-history-item b { flex-shrink: 0; font-weight: 500; }
.task-history-item.is-selected { color: var(--color-accent); background: var(--color-accent-soft); }

@media (max-width: 42rem) { .page-title > span { display: none; } .import-action { min-height: 2.75rem; } }
.library-toolbar { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 16px; margin: 0 0 28px; }
.library-toolbar > * { position: relative; display: flex; flex-direction: row; align-items: center; justify-content: start; gap: 12px; min-width: 0; min-height: 82px; margin: 0; padding: 18px 20px; border: 1px solid var(--color-rule); border-radius: 10px; background: var(--color-surface); color: var(--color-ink-2); font-size: 13px; font-weight: 500; text-align: left; text-decoration: none; isolation: isolate; transition: border-color 180ms, background 180ms, transform 220ms var(--ease-out); }
.library-toolbar > *:hover { background: var(--color-paper); border-color: var(--color-rule-2); }
.library-toolbar > * > svg:first-child { box-sizing: content-box; padding: 9px; border-radius: 9px; color: var(--color-purple); background: var(--color-purple-soft); flex-shrink: 0; }
.library-toolbar > a > svg:first-child { color: var(--color-blue); background: var(--color-blue-soft); }
.library-toolbar > button > svg:first-child { color: var(--color-amber); background: var(--color-amber-soft); }
.library-toolbar > a > svg:last-child { margin-left: auto; color: var(--color-faint); }
.library-toolbar > button > span:last-child:not(:first-of-type) { margin-left: auto; color: var(--color-muted); font-size: 12px; }
.current-view > span { width: auto; height: auto; border-radius: 0; background: transparent; }
@media (max-width: 48rem) { .library-toolbar { gap: 10px; } .library-toolbar > * { flex-direction: column; justify-content: center; gap: 10px; padding: 16px 8px; font-size: 12px; } .library-toolbar > a > svg:last-child { display: none; } .library-toolbar > button > span:last-child:not(:first-of-type) { position: absolute; top: 6px; right: 10px; } }
/* RewampUI spotlight: confined to actionable entries, never over text. */
.library-toolbar > :is(a, button)::before { content: ""; position: absolute; inset: 0; border-radius: inherit; pointer-events: none; z-index: -1; opacity: 0; background: radial-gradient(180px circle at var(--spot-x, 50%) var(--spot-y, 50%), var(--color-purple-glow), transparent 80%); transition: opacity 220ms var(--ease-out); }
.library-toolbar > :is(a, button):is(:hover, :focus-visible)::before { opacity: .65; }
.library-toolbar > :is(a, button) > svg { transition: transform 240ms var(--ease-out); }
.library-toolbar > a:is(:hover, :focus-visible) > svg:last-child { transform: translate(2px, -2px); }
.library-toolbar > button:is(:hover, :focus-visible) > svg:first-child { transform: rotate(-12deg); }
@media (hover: hover) and (pointer: fine) { .library-toolbar > :is(a, button):hover { transform: translateY(-2px); } }
@media (prefers-reduced-motion: reduce) { .library-toolbar > *, .library-toolbar > :is(a, button) > svg, .library-toolbar > :is(a, button)::before { transition: none; transform: none !important; } .library-toolbar > :is(a, button)::before { display: none; } }
</style>
