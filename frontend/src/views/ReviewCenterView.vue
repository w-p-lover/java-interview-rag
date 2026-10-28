<script setup lang="ts">
import {
  AlertTriangle,
  ArrowRight,
  BookOpenCheck,
  CalendarClock,
  CheckCircle2,
  Clock3,
  ListChecks,
  MessageCircleQuestion,
  RefreshCw,
} from "@lucide/vue";
import { computed, onMounted, shallowRef } from "vue";
import { useRouter } from "vue-router";

import {
  completeInterviewReviewTask,
  scheduleInterviewReviewTask,
} from "@/api/interview";
import {
  completeKnowledgeReviewTask,
  scheduleKnowledgeReviewTask,
} from "@/api/knowledge";
import { resolveApiError } from "@/api/request";
import {
  useUnifiedReviewCenter,
  type UnifiedReviewItem,
  type UnifiedReviewKind,
  type UnifiedReviewTiming,
} from "@/composables/useUnifiedReviewCenter";

type ReviewFilter = "ALL" | "DUE" | "UPCOMING" | UnifiedReviewKind;

const router = useRouter();
const activeFilter = shallowRef<ReviewFilter>("ALL");
const {
  items,
  summary,
  interviewError,
  knowledgeError,
  loading,
  sessionCount,
  load,
} = useUnifiedReviewCenter();

const filters = computed(() => [
  { id: "ALL" as const, label: "全部", count: loading.value || hasPartialFailure.value ? "—" : summary.value.total },
  { id: "DUE" as const, label: "今日与逾期", count: loading.value || hasPartialFailure.value ? "—" : summary.value.due },
  { id: "UPCOMING" as const, label: "后续计划", count: loading.value || hasPartialFailure.value ? "—" : items.value.filter((item) => item.timing === "UPCOMING").length },
  { id: "INTERVIEW" as const, label: "面试复习", count: loading.value || interviewError.value ? "—" : summary.value.interview },
  { id: "KNOWLEDGE" as const, label: "知识复习", count: loading.value || knowledgeError.value ? "—" : summary.value.knowledge },
]);

const visibleItems = computed(() => items.value.filter((item) => {
  if (activeFilter.value === "ALL") {
    return true;
  }
  if (activeFilter.value === "DUE") {
    return item.timing !== "UPCOMING" && item.status === "PENDING";
  }
  if (activeFilter.value === "UPCOMING") {
    return item.timing === "UPCOMING";
  }
  return item.kind === activeFilter.value;
}));

const hasPartialFailure = computed(() => Boolean(interviewError.value || knowledgeError.value));
const filterHasFailure = computed(() => activeFilter.value === "INTERVIEW"
  ? Boolean(interviewError.value)
  : activeFilter.value === "KNOWLEDGE"
    ? Boolean(knowledgeError.value) : hasPartialFailure.value);
const actionLoadingKey = shallowRef("");
const actionError = shallowRef("");

function formatDate(date: string): string {
  return date.replaceAll("-", ".");
}

function timingLabel(timing: UnifiedReviewTiming, status: UnifiedReviewItem["status"]): string {
  if (status === "COMPLETED") {
    return "已完成";
  }
  if (timing === "OVERDUE") {
    return "已逾期";
  }
  return timing === "TODAY" ? "今天复习" : "后续计划";
}

function scoreLabel(item: UnifiedReviewItem): string {
  return item.latestOverallScore == null ? "尚未练习" : `最近 ${item.latestOverallScore} 分`;
}

function kindLabel(kind: UnifiedReviewKind): string {
  return kind === "INTERVIEW" ? "面试复习" : "知识复习";
}

async function openItem(item: UnifiedReviewItem): Promise<void> {
  if (item.kind === "INTERVIEW" && item.sessionId) {
    await router.push({ name: "interview", query: { sessionId: item.sessionId, taskId: item.taskId } });
    return;
  }
  await router.push({ name: "knowledge-answer", query: { reviewTaskId: item.taskId } });
}

async function completeItem(item: UnifiedReviewItem): Promise<void> {
  actionLoadingKey.value = item.key;
  actionError.value = "";
  try {
    if (item.kind === "INTERVIEW" && item.sessionId) {
      await completeInterviewReviewTask(item.sessionId, item.taskId);
    } else {
      await completeKnowledgeReviewTask(item.taskId);
    }
    await load();
  } catch (error) {
    actionError.value = resolveApiError(error, "完成复习任务失败");
  } finally {
    actionLoadingKey.value = "";
  }
}

async function scheduleItem(item: UnifiedReviewItem, event: Event): Promise<void> {
  const plannedReviewDate = (event.target as HTMLInputElement).value || null;
  actionLoadingKey.value = item.key;
  actionError.value = "";
  try {
    if (item.kind === "INTERVIEW" && item.sessionId) {
      await scheduleInterviewReviewTask(item.sessionId, item.taskId, plannedReviewDate);
    } else {
      await scheduleKnowledgeReviewTask(item.taskId, plannedReviewDate);
    }
    await load();
  } catch (error) {
    actionError.value = resolveApiError(error, "调整复习计划失败");
  } finally {
    actionLoadingKey.value = "";
  }
}

function refresh(): void {
  void load();
}

onMounted(load);
</script>

<template>

  <main id="main-content" class="review-center" tabindex="-1">
    <header class="review-heading">
      <div>
        <h1>复习中心</h1>
      </div>
      <button type="button" class="refresh-action" :disabled="loading" @click="refresh">
        <RefreshCw :size="17" aria-hidden="true" />
        <span>{{ loading ? "正在刷新…" : "刷新路径" }}</span>
      </button>
    </header>

    <div class="review-layout">
    <div class="review-queue">
    <section id="review-filters" class="review-controls" aria-labelledby="review-filter-title" tabindex="-1">
      <div>
        <h2 id="review-filter-title">复习队列</h2>
        <p>面试路径读取浏览器最近 {{ sessionCount }} 场会话；知识路径读取当前知识复习任务。</p>
      </div>
      <div class="review-filters" role="group" aria-label="筛选复习任务">
        <button
          v-for="filter in filters"
          :key="filter.id"
          type="button"
          :class="{ active: activeFilter === filter.id }"
          :aria-pressed="activeFilter === filter.id"
          @click="activeFilter = filter.id"
        >
          {{ filter.label }}
          <span>{{ filter.count }}</span>
        </button>
      </div>
    </section>

    <div v-if="hasPartialFailure" class="partial-errors" aria-label="部分路径加载状态">
      <p v-if="interviewError" role="alert">
        <AlertTriangle :size="16" aria-hidden="true" />
        <span>{{ interviewError }}</span>
      </p>
      <p v-if="knowledgeError" role="alert">
        <AlertTriangle :size="16" aria-hidden="true" />
        <span>{{ knowledgeError }}</span>
      </p>
    </div>

    <p v-if="actionError" class="action-error" role="alert">{{ actionError }}</p>

    <section id="review-list" class="review-list" aria-live="polite" tabindex="-1">
      <div v-if="loading && !items.length" class="review-state" aria-busy="true">
        正在整理复习路径…
      </div>

      <div v-else-if="!visibleItems.length && filterHasFailure" class="review-empty">
        <AlertTriangle :size="28" aria-hidden="true" />
        <h2>复习任务未能完整加载</h2>
        <button type="button" class="refresh-action" :disabled="loading" @click="refresh">重新读取</button>
      </div>

      <div v-else-if="!visibleItems.length" class="review-empty">
        <ListChecks :size="28" aria-hidden="true" />
        <div>
          <h2>{{ activeFilter !== "ALL" || summary.total ? "当前筛选没有任务" : "还没有可复习内容" }}</h2>
          <p v-if="activeFilter === 'ALL' && !summary.total && !sessionCount">
            完成模拟面试或在知识问答中确认创建复习任务后，这里会自动汇总下一次练习。
          </p>
          <p v-else>可以切换筛选条件，或刷新获取最新学习路径。</p>
        </div>
      </div>

      <ol v-else>
        <li v-for="item in visibleItems" :key="item.key">
          <div class="review-kind" :class="item.kind.toLowerCase()">
            <BookOpenCheck v-if="item.kind === 'INTERVIEW'" :size="18" aria-hidden="true" />
            <MessageCircleQuestion v-else :size="18" aria-hidden="true" />
          </div>
          <div class="review-copy">
            <div class="review-item-heading">
              <div>
                <span>{{ kindLabel(item.kind) }}</span>
                <strong>{{ item.title }}</strong>
              </div>
              <span class="timing-badge" :class="[item.timing.toLowerCase(), { completed: item.status === 'COMPLETED' }]">
                {{ timingLabel(item.timing, item.status) }}
              </span>
            </div>
            <p>{{ item.context }}</p>
            <small>{{ item.reason }}</small>
            <div class="review-meta">
              <span>{{ formatDate(item.recommendedReviewDate) }}</span>
              <span>间隔 {{ item.intervalDays }} 天</span>
              <span>{{ scoreLabel(item) }}</span>
              <span v-if="item.bestOverallScore != null">最佳 {{ item.bestOverallScore }} 分</span>
            </div>
          </div>
          <div class="review-actions">
            <label v-if="item.status === 'PENDING'" class="schedule-action">
              <span class="sr-only">计划复习日期</span>
              <input type="date" :value="item.plannedReviewDate ?? ''" :disabled="actionLoadingKey === item.key" @change="scheduleItem(item, $event)" />
            </label>
            <button v-if="item.status === 'PENDING'" type="button" class="complete-action" :disabled="actionLoadingKey === item.key" @click="completeItem(item)">
              {{ actionLoadingKey === item.key ? "处理中…" : "标记完成" }}
            </button>
            <button type="button" class="open-action" @click="openItem(item)">
              <span>进入训练</span>
              <ArrowRight :size="16" aria-hidden="true" />
            </button>
          </div>
        </li>
      </ol>
    </section>
    </div>
    <aside class="review-sidebar">
    <section id="review-overview" class="review-overview" aria-label="复习概览" tabindex="-1">
      <article>
        <ListChecks :size="19" aria-hidden="true" />
        <span>全部推荐</span>
        <strong>{{ loading || hasPartialFailure ? "—" : summary.total }}</strong>
      </article>
      <article :class="{ urgent: summary.due > 0 }">
        <CalendarClock :size="19" aria-hidden="true" />
        <span>今日与逾期</span>
        <strong>{{ loading || hasPartialFailure ? "—" : summary.due }}</strong>
      </article>
      <article :class="{ urgent: summary.overdue > 0 }">
        <Clock3 :size="19" aria-hidden="true" />
        <span>已经逾期</span>
        <strong>{{ loading || hasPartialFailure ? "—" : summary.overdue }}</strong>
      </article>
      <article>
        <CheckCircle2 :size="19" aria-hidden="true" />
        <span>已有练习记录</span>
        <strong>{{ loading || hasPartialFailure ? "—" : summary.practiced }}</strong>
      </article>
    </section>

    </aside>
    </div>
  </main>
</template>

<style scoped lang="scss">
.review-center { display: grid; gap: 28px; }
.review-heading { display: flex; align-items: center; justify-content: space-between; gap: 20px; }
h1, h2, p { margin: 0; }
h1 { font-size: var(--text-2xl); }
h2 { font-size: 16px; font-weight: 600; }
.refresh-action, .open-action, .complete-action { display: inline-flex; align-items: center; justify-content: center; gap: 8px; min-height: 38px; padding: 8px 14px; border: 1px solid var(--color-control-border); border-radius: 7px; background: var(--color-surface); font-size: 13px; font-weight: 500; white-space: nowrap; }
.refresh-action svg { color: var(--color-muted); }
.open-action { background: var(--color-accent); border-color: var(--color-accent); color: var(--color-accent-ink); }
.review-layout { display: grid; grid-template-columns: minmax(0, 1fr) 228px; gap: 24px; align-items: start; }
.review-queue { background: var(--color-surface); min-width: 0; border: 1px solid var(--color-rule); border-radius: 10px; overflow: clip; }
.review-controls { display: grid; gap: 20px; padding: 22px 22px 0; }
.review-controls p { margin-top: 6px; max-width: 40em; color: var(--color-muted); font-size: 13px; line-height: 1.7; }
.review-filters { display: flex; flex-wrap: wrap; gap: 4px; border-bottom: 1px solid var(--color-rule); }
.review-filters button { display: inline-flex; align-items: center; gap: 7px; min-height: 40px; padding: 6px 9px 12px; border: 0; border-bottom: 2px solid transparent; background: transparent; color: var(--color-muted); font-size: 13px; }
.review-filters button.active { color: var(--color-ink); border-bottom-color: var(--color-ink); font-weight: 600; }
.review-filters button span { display: grid; place-items: center; min-width: 18px; height: 18px; padding-inline: 4px; border-radius: 5px; background: var(--color-paper-2); color: var(--color-muted); font-size: 11px; font-variant-numeric: tabular-nums; }
.partial-errors { display: grid; gap: 8px; padding: 16px 22px 0; }
.partial-errors p { display: flex; align-items: start; gap: 8px; color: var(--color-warning); background: var(--color-warning-soft); padding: 10px 12px; border-radius: 6px; font-size: 13px; }
.partial-errors svg { flex-shrink: 0; margin-top: 2px; }
.action-error { margin: 16px 22px; color: var(--color-error); font-size: 13px; }
.review-overview { border: 1px solid var(--color-rule); border-radius: 10px; padding: 6px 20px; background: var(--color-paper); }
.review-overview article { display: grid; grid-template-columns: 32px 1fr auto; align-items: center; gap: 10px; padding: 20px 0; }
.review-overview article + article { border-top: 1px solid var(--color-rule); }
.review-overview article svg { width: 32px; height: 32px; padding: 7px; color: var(--color-purple); background: var(--color-purple-soft); border-radius: 8px; }
.review-overview article:nth-child(2) svg { color: var(--color-amber); background: var(--color-amber-soft); }
.review-overview article:nth-child(3) svg { color: var(--color-coral); background: var(--color-coral-soft); }
.review-overview article:nth-child(4) svg { color: var(--color-green); background: var(--color-green-soft); }
.review-overview article span { color: var(--color-muted); font-size: 13px; }
.review-overview article strong { font-size: 22px; font-weight: 550; font-variant-numeric: tabular-nums; }
.urgent strong { color: var(--color-warning); }
.review-list { min-width: 0; }
.review-state, .review-empty { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 16px; padding: 48px 24px; text-align: center; }
.review-empty > svg { box-sizing: content-box; padding: 12px; border: 1px solid var(--color-rule); border-radius: 12px; color: var(--color-green); background: var(--color-paper); }
.review-empty h2 { font-size: 15px; }
.review-empty p { max-width: 30em; margin: 8px auto 0; color: var(--color-muted); font-size: 13px; line-height: 1.8; }
.review-list ol { margin: 0; padding: 0; list-style: none; }
.review-list li { display: grid; grid-template-columns: 32px minmax(0, 1fr); align-items: start; gap: 12px; padding: 20px 22px; border-bottom: 1px solid var(--color-rule); }
.review-list li:last-child { border-bottom: 0; }
.review-kind { display: grid; place-items: center; width: 32px; height: 32px; border: 1px solid var(--color-rule); border-radius: 7px; color: var(--color-blue); background: var(--color-blue-soft); }
.review-kind.knowledge { color: var(--color-green); background: var(--color-green-soft); }
.review-copy { display: grid; gap: 8px; min-width: 0; }
.review-item-heading { display: flex; justify-content: space-between; align-items: start; gap: 12px; }
.review-item-heading > div { display: grid; gap: 4px; }
.review-item-heading > div span, .review-copy small, .review-meta { color: var(--color-muted); font-size: 13px; }
.review-item-heading strong { font-size: 15px; font-weight: 600; overflow-wrap: anywhere; }
.review-copy p { font-size: 13px; color: var(--color-ink-2); }
.timing-badge { flex-shrink: 0; padding: 3px 7px; border-radius: 5px; background: var(--color-paper-2); color: var(--color-muted); font-size: 11px; }
.timing-badge.overdue, .timing-badge.today { color: var(--color-warning); background: var(--color-warning-soft); }
.timing-badge.completed { color: var(--color-success); background: var(--color-success-soft); }
.review-meta { display: flex; flex-wrap: wrap; gap: 10px; }
.review-actions { grid-column: 2; display: flex; flex-wrap: wrap; gap: 8px; margin-top: 4px; }
.sr-only { position: absolute; width: 1px; height: 1px; padding: 0; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
.review-actions input { max-width: 144px; min-height: 34px; padding: 6px; border: 1px solid var(--color-control-border); border-radius: 6px; background: var(--color-surface); font-size: 13px; }
@media (max-width: 78rem) { .review-layout { grid-template-columns: minmax(0, 1fr); } .review-sidebar { grid-row: auto; } .review-overview { display: grid; grid-template-columns: repeat(4, 1fr); padding: 16px; gap: 12px; } .review-overview article { grid-template-columns: 1fr auto; gap: 10px; padding: 0 12px; } .review-overview article + article { border-top: 0; border-left: 1px solid var(--color-rule); } .review-overview article svg { grid-row: 1; } .review-overview article span { grid-row: 2; grid-column: 1 / -1; } .review-overview article strong { grid-row: 1; } }
@media (max-width: 40rem) { .review-center { gap: 22px; } .review-overview { grid-template-columns: 1fr 1fr; gap: 20px 8px; } .review-overview article:nth-child(3) { border-left: 0; } .review-controls { padding: 18px 16px 0; } .partial-errors { padding-inline: 16px; } .review-filters { gap: 0; } .review-filters button { padding-inline: 6px; } .review-empty { padding: 36px 20px; } .review-item-heading { flex-wrap: wrap; } .review-list li { padding: 18px 16px; } }
@media (max-width: 48rem) {
  .refresh-action, .open-action, .complete-action, .review-filters button, .review-actions input { min-height: 44px; }
}
</style>
