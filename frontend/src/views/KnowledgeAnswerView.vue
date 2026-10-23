<script setup lang="ts">
import { computed, nextTick, onMounted, shallowRef } from "vue";
import { FileSearch, LibraryBig, MessageCircleQuestion, ListChecks } from "@lucide/vue";
import { useRoute } from "vue-router";

import KnowledgeAnswerPanel from "@/components/knowledge/KnowledgeAnswerPanel.vue";
import KnowledgeLibraryWorkspace from "@/components/knowledge/KnowledgeLibraryWorkspace.vue";
import KnowledgeQuestionComposer from "@/components/knowledge/KnowledgeQuestionComposer.vue";
import KnowledgeSearchPanel from "@/components/knowledge/KnowledgeSearchPanel.vue";
import {
  KNOWLEDGE_QUESTION_MAX_LENGTH,
  useKnowledgeAnswer,
} from "@/composables/useKnowledgeAnswer";
import {
  KNOWLEDGE_SEARCH_MAX_LENGTH,
  useKnowledgeSearch,
} from "@/composables/useKnowledgeSearch";
import { completeKnowledgeReviewTask, createKnowledgeReviewTask, getKnowledgeReviewAttempts, getKnowledgeReviewPath, getKnowledgeReviewTasks, scheduleKnowledgeReviewTask, submitKnowledgeReviewAttempt, type KnowledgeAnswerClaimEvidence, type KnowledgeReviewAttempt, type KnowledgeReviewPathResult, type KnowledgeReviewTask } from "@/api/knowledge";
import KnowledgeReviewTaskList from "@/components/knowledge/KnowledgeReviewTaskList.vue";

type KnowledgeMode = "catalog" | "search" | "answer";

const route = useRoute();
const highlightedReviewTaskId = computed(() => {
  const taskId = typeof route.query.reviewTaskId === "string" ? route.query.reviewTaskId.trim() : "";
  return taskId.length <= 100 ? taskId : "";
});
const initialMode = route.query.mode;
const activeMode = shallowRef<KnowledgeMode>(
  initialMode === "search" || initialMode === "answer" ? initialMode : "catalog",
);
const reviewTasks = shallowRef<KnowledgeReviewTask[]>([]);
const reviewAttempts = shallowRef<Record<string, KnowledgeReviewAttempt[]>>({});
const reviewError = shallowRef("");
const reviewPath = shallowRef<KnowledgeReviewPathResult | null>(null);

const {
  question,
  submittedQuestion,
  result,
  loading,
  streaming,
  error,
  submit,
  clear,
  cancel,
} = useKnowledgeAnswer();
const {
  query,
  submittedQuery,
  result: searchResult,
  loading: searchLoading,
  error: searchError,
  search,
  clear: clearSearch,
} = useKnowledgeSearch();
const reviewOpen = shallowRef(Boolean(highlightedReviewTaskId.value));
if (typeof route.query.q === "string") query.value = route.query.q.slice(0, KNOWLEDGE_SEARCH_MAX_LENGTH);
const activeError = computed(() => activeMode.value === "catalog" ? "" : activeMode.value === "answer" ? error.value : searchError.value);

function handleSubmit(): void {
  void submit();
}

function handleSearch(): void {
  void search();
}

let pendingComposerFocus = false;
function focusComposer(): void {
  if (!pendingComposerFocus) return;
  document.getElementById("knowledge-question-input")?.focus();
  pendingComposerFocus = false;
}

function handleAskFromSearch(searchQuery: string): void {
  pendingComposerFocus = true;
  clear();
  question.value = searchQuery;
  activeMode.value = "answer";
}

async function handleSearchFromOutline(searchQuery: string): Promise<void> {
  const alreadySearching = activeMode.value === "search";
  pendingComposerFocus = true;
  clearSearch();
  query.value = searchQuery;
  activeMode.value = "search";
  await nextTick();
  if (alreadySearching) focusComposer();
}

async function handleAddReview(claim: KnowledgeAnswerClaimEvidence): Promise<void> {
  if (!submittedQuestion.value) return;
  reviewError.value = "";
  try {
    const task = await createKnowledgeReviewTask(submittedQuestion.value, claim);
    reviewTasks.value = [task, ...reviewTasks.value.filter((item) => item.id !== task.id)];
  } catch (error) {
    reviewError.value = error instanceof Error ? error.message : "加入复习失败";
  }
}

async function handleCompleteReview(task: KnowledgeReviewTask): Promise<void> {
  try {
    const updated = await completeKnowledgeReviewTask(task.id);
    reviewTasks.value = reviewTasks.value.map((item) => item.id === task.id ? updated : item);
    reviewPath.value = await getKnowledgeReviewPath();
  }
  catch (error) { reviewError.value = error instanceof Error ? error.message : "完成复习失败"; }
}

async function handleScheduleReview(task: KnowledgeReviewTask, event: Event): Promise<void> {
  const date = (event.target as HTMLInputElement).value || null;
  try {
    const updated = await scheduleKnowledgeReviewTask(task.id, date);
    reviewTasks.value = reviewTasks.value.map((item) => item.id === task.id ? updated : item);
    reviewPath.value = await getKnowledgeReviewPath();
  }
  catch (error) { reviewError.value = error instanceof Error ? error.message : "安排复习失败"; }
}

async function handleSubmitReview(task: KnowledgeReviewTask, answer: string): Promise<void> {
  try {
    await submitKnowledgeReviewAttempt(task.id, answer);
    reviewAttempts.value = { ...reviewAttempts.value, [task.id]: await getKnowledgeReviewAttempts(task.id) };
    reviewPath.value = await getKnowledgeReviewPath();
    reviewError.value = "复习回答已提交并完成评分。";
  } catch (error) { reviewError.value = error instanceof Error ? error.message : "复习评分失败"; }
}

onMounted(async () => {
  try {
    reviewTasks.value = await getKnowledgeReviewTasks();
    reviewPath.value = await getKnowledgeReviewPath();
    await nextTick();
    await focusReviewTask(highlightedReviewTaskId.value);
  }
  catch (error) { reviewError.value = error instanceof Error ? error.message : "复习任务加载失败"; }
});

async function focusReviewTask(taskId: string): Promise<void> {
  if (!taskId) {
    return;
  }
  reviewOpen.value = true;
  await nextTick();
  const target = document.getElementById(`knowledge-review-task-${taskId}`)
    ?? document.getElementById("knowledge-review-tasks");
  target?.scrollIntoView({ block: "start" });
  target?.focus({ preventScroll: true });
}

const reviewTaskIds = computed(() => Object.fromEntries(reviewTasks.value.map((task) => [task.claim, task.id])));
</script>

<template>

  <main id="main-content" class="answer-workspace" tabindex="-1">
    <header class="answer-heading">
      <h1>知识问答</h1>
    </header>

    <div class="mode-switch" :style="{ '--mode-index': activeMode === 'catalog' ? 0 : activeMode === 'search' ? 1 : 2 }" role="group" aria-label="资料使用方式">
      <button
        type="button"
        :aria-pressed="activeMode === 'catalog'"
        :class="{ 'is-active': activeMode === 'catalog' }"
        @click="activeMode = 'catalog'"
      >
        <LibraryBig :size="17" aria-hidden="true" />
        <span>资料目录</span>
      </button>
      <button
        type="button"
        :aria-pressed="activeMode === 'search'"
        :class="{ 'is-active': activeMode === 'search' }"
        @click="activeMode = 'search'"
      >
        <FileSearch :size="17" aria-hidden="true" />
        <span>查资料</span>
      </button>
      <button
        type="button"
        :aria-pressed="activeMode === 'answer'"
        :class="{ 'is-active': activeMode === 'answer' }"
        @click="activeMode = 'answer'"
      >
        <MessageCircleQuestion :size="17" aria-hidden="true" />
        <span>问资料库</span>
      </button>
    </div>

    <p v-if="activeError" class="error-banner" role="alert">{{ activeError }}</p>

    <Transition name="workspace-mode" mode="out-in" @after-enter="focusComposer">
    <KeepAlive include="KnowledgeLibraryWorkspace" :max="1">
    <KnowledgeLibraryWorkspace v-if="activeMode === 'catalog'" @search="handleSearchFromOutline" />

    <div v-else-if="activeMode === 'answer'" class="answer-grid" :key="activeMode">
      <KnowledgeQuestionComposer
        v-model="question"
        :busy="loading"
        :has-result="Boolean(result)"
        :max-length="KNOWLEDGE_QUESTION_MAX_LENGTH"
        @submit="handleSubmit"
        @clear="clear"
        @cancel="cancel"
      />
      <KnowledgeAnswerPanel
        :loading="loading"
        :streaming="streaming"
        :question="submittedQuestion"
        :result="result"
        :review-task-ids="reviewTaskIds"
        @add-review="handleAddReview"
      />
    </div>

    <div v-else class="answer-grid" :key="activeMode">
      <KnowledgeQuestionComposer
        v-model="query"
        mode="search"
        :busy="searchLoading"
        :has-result="Boolean(searchResult)"
        :max-length="KNOWLEDGE_SEARCH_MAX_LENGTH"
        @submit="handleSearch"
        @clear="clearSearch"
      />
      <KnowledgeSearchPanel
        :loading="searchLoading"
        :query="submittedQuery"
        :result="searchResult"
        @ask="handleAskFromSearch"
      />
    </div>
    </KeepAlive>
    </Transition>
    <p v-if="reviewError" class="review-error" role="alert">{{ reviewError }}</p>
    <details v-if="reviewTasks.length" :open="reviewOpen" class="answer-reviews" @toggle="reviewOpen = ($event.target as HTMLDetailsElement).open">
      <summary><ListChecks :size="16" aria-hidden="true" />知识复习 · {{ reviewTasks.length }}</summary>
    <KnowledgeReviewTaskList
      :tasks="reviewTasks"
      :attempts-by-task-id="reviewAttempts"
      :review-path="reviewPath"
      :highlighted-task-id="highlightedReviewTaskId"
      @complete="handleCompleteReview"
      @schedule="handleScheduleReview"
      @submit="handleSubmitReview"
    />

    </details>


  </main>
</template>

<style scoped lang="scss">
.answer-workspace {
  display: grid;


}

.answer-heading {
  display: flex;
  align-items: end;
  justify-content: space-between;
  gap: var(--space-xl);
  margin-bottom: var(--space-lg);
  padding-bottom: 0;
  border-bottom: 0;
}

h1,
.error-banner {
  margin: 0;
}

h1 {
  color: var(--color-ink);
  font-family: var(--font-display);
  font-size: var(--text-2xl);
  letter-spacing: 0;
  line-height: 1.1;
  text-wrap: balance;
}

.mode-switch {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  position: relative;
  isolation: isolate;
  width: min(26rem, 100%);
  margin-bottom: var(--space-lg);
  padding: var(--space-2xs);
  gap: 0;
  border: 1px solid var(--color-rule);
  border-radius: 999px;
  background: var(--color-paper-2);
}

.mode-switch button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: var(--space-xs);
  min-height: 2.75rem;
  padding-inline: var(--space-md);
  border: 0;
  border-radius: 999px;
  color: var(--color-muted);
  background: transparent;
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 700;
}

.mode-switch button.is-active {
  color: var(--color-accent-strong);
  background: transparent;
}

.mode-switch button:focus-visible {
  outline: var(--rule-focus) solid var(--color-focus);
  outline-offset: var(--rule-thin);
}

.error-banner {
  margin-bottom: var(--space-md);
  padding: var(--space-sm) var(--space-md);
  border: var(--rule-thin) solid var(--color-error-rule);
  border-radius: var(--radius-control);
  color: var(--color-error);
  background: var(--color-error-soft);
  font-size: var(--text-sm);
}

.answer-grid {
  display: grid;
  grid-template-columns: minmax(0, 0.8fr) minmax(0, 1.2fr);
  align-items: start;
  gap: var(--space-lg);
}




@media (max-width: 58rem) {
  .answer-heading {
    align-items: start;
    flex-direction: column;
    gap: var(--space-sm);
  }

  .answer-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--space-xl);
  }

}

@media (max-width: 40rem) {


  h1 {
    font-size: var(--text-xl);
  }

  .mode-switch {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    width: 100%;
  }

  .mode-switch button {
    min-width: 0;
    padding-inline: var(--space-xs);
  }
}

@media (hover: hover) and (pointer: fine) {
  .mode-switch button:hover:not(.is-active) {
    color: var(--color-ink-2);
    background: var(--color-paper-3);
  }
}
.answer-reviews { margin-top: var(--space-xl); border-top: 1px solid var(--color-rule); padding-top: var(--space-md); }
.answer-reviews summary { display: flex; align-items: center; gap: var(--space-xs); width: fit-content; min-height: 2.75rem; color: var(--color-muted); cursor: pointer; }
.workspace-mode-enter-active, .workspace-mode-leave-active { transition: opacity 160ms var(--ease-out), transform 160ms var(--ease-out); }
.workspace-mode-enter-from { opacity: 0; transform: translateY(6px); }
.workspace-mode-leave-to { opacity: 0; }
@media (prefers-reduced-motion: reduce) { .workspace-mode-enter-active, .workspace-mode-leave-active { transition: none; } .workspace-mode-enter-from { transform: none; } }
.review-error { color: var(--color-error); font-size: var(--text-xs); margin-top: var(--space-lg); }
.mode-switch::before { content: ""; position: absolute; z-index: -1; inset: var(--space-2xs) auto var(--space-2xs) var(--space-2xs); width: calc((100% - var(--space-2xs) * 2) / 3); border: 1px solid var(--color-rule); border-radius: 999px; background: var(--color-surface); transform: translateX(calc(var(--mode-index) * 100%)); transition: transform 220ms var(--ease-out); }
@media (prefers-reduced-motion: reduce) { .mode-switch::before { transition: none; } }
.answer-grid { grid-template-columns: minmax(0, 1fr); gap: 24px; }
.mode-switch { width: fit-content; grid-template-columns: repeat(3, minmax(100px, 1fr)); border: 0; padding: 4px; border-radius: 8px; background: var(--color-paper-2); margin-bottom: 28px; }
.mode-switch button { min-height: 34px; padding-inline: 16px; border-radius: 6px; font-size: 13px; font-weight: 500; }
.mode-switch::before { border-radius: 6px; border-color: var(--color-rule); box-shadow: 0 1px 3px #20212408; }
@media (max-width: 40rem) { .mode-switch { width: 100%; grid-template-columns: repeat(3, minmax(0, 1fr)); } .mode-switch button { padding-inline: 8px; gap: 6px; } }
</style>
