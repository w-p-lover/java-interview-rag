<script setup lang="ts">
import { onBeforeUnmount, onMounted, shallowRef, useTemplateRef } from "vue";
import { Plus, History, ArrowUpRight } from "@lucide/vue";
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
      <span class="current-view"><span aria-hidden="true"></span>全部资料</span>
      <RouterLink to="/answer?mode=search">查找原文<ArrowUpRight :size="15" aria-hidden="true" /></RouterLink>
      <button id="import-result" type="button" @click="importOpen = true"><History :size="16" aria-hidden="true" />导入任务<span v-if="recentTasks.length">{{ recentTasks.length }}</span></button>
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
.workspace { margin-left: var(--workspace-rail); padding: var(--workspace-top) var(--workspace-gutter) var(--space-2xl); }
.page-heading { display: flex; align-items: center; justify-content: space-between; gap: var(--space-md); margin-bottom: var(--space-xl); }
.page-title { display: flex; align-items: center; gap: var(--space-md); }
.page-title h1 { margin: 0; font-size: var(--text-2xl); font-weight: 650; }
.page-title > span { border-left: 1px solid var(--color-rule); padding-left: var(--space-md); color: var(--color-muted); font-size: var(--text-xs); }
.import-action { display: inline-flex; align-items: center; justify-content: center; gap: var(--space-xs); min-height: 2.5rem; padding: var(--space-xs) var(--space-md); border: 0; border-radius: var(--radius-control); color: var(--color-accent-ink); background: var(--color-accent); font-weight: 600; white-space: nowrap; }
.library-toolbar { display: flex; align-items: center; gap: var(--space-lg); margin-bottom: var(--space-md); min-height: 2.75rem; }
.library-toolbar a, .library-toolbar button, .current-view { display: inline-flex; align-items: center; gap: var(--space-xs); min-height: 2.75rem; color: var(--color-muted); font-size: var(--text-sm); text-decoration: none; }
.library-toolbar button { padding: 0; border: 0; background: transparent; }
.library-toolbar a { margin-left: auto; }
.current-view { color: var(--color-ink); font-weight: 600; }
.current-view > span { width: 6px; height: 6px; border-radius: 50%; background: var(--color-accent); }
.import-outcome { margin-top: var(--space-xl); }
.history-error { color: var(--color-error); font-size: var(--text-sm); }
.task-history { margin-bottom: var(--space-lg); }
.task-history summary { cursor: pointer; font-weight: 600; padding-bottom: var(--space-sm); }
.task-history-item { display: flex; justify-content: space-between; align-items: center; gap: var(--space-sm); width: 100%; min-width: 0; min-height: 2.75rem; padding: var(--space-xs); border: 0; border-top: 1px solid var(--color-rule); background: transparent; text-align: left; font-size: var(--text-xs); }
.task-history-item span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.task-history-item b { flex-shrink: 0; font-weight: 500; }
.task-history-item.is-selected { color: var(--color-accent); background: var(--color-accent-soft); }
@media (max-width: 68rem) { .workspace { margin-left: 0; } }
@media (max-width: 42rem) { .workspace { padding: var(--space-lg) var(--space-md); } .page-title > span { display: none; } .library-toolbar { gap: var(--space-md); } .import-action { min-height: 2.75rem; } }
</style>
