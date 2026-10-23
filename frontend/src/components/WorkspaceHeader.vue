<script setup lang="ts">
import { computed, onMounted, onUnmounted, shallowRef, useTemplateRef } from "vue";
import { Activity, BookOpen, BookOpenCheck, Database, FileUser, FlaskConical, ListChecks, MessageCircleQuestion, Search, Settings2 } from "@lucide/vue";

import CommandPalette, { type WorkspaceCommand } from "@/components/CommandPalette.vue";

const paletteOpen = shallowRef(false);
const searchTrigger = useTemplateRef<HTMLButtonElement>("searchTrigger");

const props = withDefaults(defineProps<{
  mode?: "knowledge" | "answer" | "interview" | "question-bank" | "review" | "resumes" | "observability" | "model-providers" | "evaluations";
}>(), {
  mode: "knowledge",
});

const commands = computed<WorkspaceCommand[]>(() => {
  if (props.mode === "question-bank") {
    return [
      { id: "bank-configuration", label: "出题配置", description: "选择资料、Skill 和题量" },
      { id: "bank-tasks", label: "出题任务", description: "查看生成进度与恢复失败任务" },
      { id: "bank-questions", label: "题目列表", description: "筛选、审核并选择面试题目" },
    ];
  }
  if (props.mode === "interview") {
    return [
      { id: "interview-setup", label: "准备面试", description: "上传简历并设置题目数量" },
      { id: "interview-progress", label: "面试进度", description: "查看当前题号和整场进度" },
      { id: "current-question", label: "当前题目", description: "回到正在回答的问题" },
      { id: "latest-feedback", label: "上一题反馈", description: "查看评分和改进建议" },
      { id: "interview-report", label: "本场结果", description: "查看完成后的总分和复习题目" },
    ];
  }
  if (props.mode === "answer") {
    return [
      { id: "knowledge-question", label: "提出问题", description: "编辑当前要查询的问题" },
      { id: "knowledge-answer", label: "查看回答", description: "回到本次资料库回答" },
      { id: "knowledge-sources", label: "依据资料", description: "核对命中的原始资料" },
    ];
  }
  if (props.mode === "observability") {
    return [
      { id: "observability-overview", label: "运行概览", description: "查看业务请求和失败率" },
      { id: "observability-operations", label: "路由表现", description: "查看各业务路由耗时" },
    ];
  }
  if (props.mode === "model-providers") {
    return [
      { id: "model-provider-overview", label: "Provider 概览", description: "查看当前 Chat 与 Embedding 配置" },
      { id: "model-provider-capabilities", label: "能力配置", description: "核对模型、端点和业务用途" },
      { id: "model-provider-tests", label: "能力验证", description: "执行固定样本连通性验证" },
    ];
  }
  if (props.mode === "evaluations") {
    return [
      { id: "evaluation-start", label: "启动实验", description: "选择检索策略和数据切分" },
      { id: "evaluation-runs", label: "实验运行", description: "查看契约、进度和恢复状态" },
      { id: "evaluation-comparison", label: "基线与候选", description: "比较指标并保存采用结论" },
    ];
  }
  if (props.mode === "review") {
    return [
      { id: "review-overview", label: "复习概览", description: "查看今日、逾期和已有练习数量" },
      { id: "review-filters", label: "筛选队列", description: "切换面试、知识和计划日期" },
      { id: "review-list", label: "复习任务", description: "打开具体复习训练" },
    ];
  }
  if (props.mode === "resumes") {
    return [
      { id: "resume-upload", label: "保存版本", description: "上传新简历或追加不可变版本" },
      { id: "resume-records", label: "简历记录", description: "选择目标岗位下的简历记录" },
      { id: "resume-versions", label: "版本历史", description: "查看并切换当前简历版本" },
    ];
  }
  return [
    { id: "import-workbench", label: "资料导入", description: "选择文件并设置来源" },
    { id: "import-result", label: "导入结果", description: "查看版本和切片" },
  ];
});

function handleGlobalShortcut(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key.toLocaleLowerCase() === "k") {
    event.preventDefault();
    paletteOpen.value ? handlePaletteClose() : (paletteOpen.value = true);
  }
}

function handleSelect(command: WorkspaceCommand): void {
  const destination = document.getElementById(command.id);
  paletteOpen.value = false;
  window.history.replaceState(window.history.state, "", `#${command.id}`);
  window.requestAnimationFrame(() => {
    if (destination instanceof HTMLButtonElement) destination.click();
    else {
      destination?.scrollIntoView({ block: "start" });
      destination?.focus({ preventScroll: true });
    }
  });
}

function handlePaletteClose(): void {
  paletteOpen.value = false;
  window.requestAnimationFrame(() => searchTrigger.value?.focus());
}

onMounted(() => {
  window.addEventListener("keydown", handleGlobalShortcut);
});

onUnmounted(() => {
  window.removeEventListener("keydown", handleGlobalShortcut);
});
</script>

<template>
  <header class="workspace-header">
    <div class="header-inner">
      <RouterLink class="brand" to="/" aria-label="Java 面试准备台首页">
        <span class="brand-mark" aria-hidden="true">J/</span>
        <span class="brand-copy">
          <strong>Java 面试台</strong>
        </span>
      </RouterLink>

      <nav class="header-links" aria-label="工作台导航">
        <RouterLink to="/" class="nav-link" aria-label="打开资料库">
          <Database :size="16" aria-hidden="true" />
          <span>资料库</span>
        </RouterLink>
        <RouterLink to="/answer" class="nav-link" aria-label="打开知识问答">
          <MessageCircleQuestion :size="16" aria-hidden="true" />
          <span>知识问答</span>
        </RouterLink>
        <RouterLink to="/interview" class="nav-link" aria-label="打开面试训练">
          <BookOpen :size="16" aria-hidden="true" />
          <span>面试训练</span>
        </RouterLink>
        <RouterLink to="/question-bank" class="nav-link" aria-label="打开知识题库" title="知识题库">
          <BookOpenCheck :size="16" aria-hidden="true" />
          <span>知识题库</span>
        </RouterLink>
        <RouterLink to="/review" class="nav-link" aria-label="打开统一复习中心">
          <ListChecks :size="16" aria-hidden="true" />
          <span>复习中心</span>
        </RouterLink>
        <RouterLink to="/resumes" class="nav-link" aria-label="打开简历中心">
          <FileUser :size="16" aria-hidden="true" />
          <span>简历中心</span>
        </RouterLink>
        <RouterLink to="/observability" class="nav-link nav-secondary-start" aria-label="打开运行观测">
          <Activity :size="16" aria-hidden="true" />
          <span>运行观测</span>
        </RouterLink>
        <RouterLink to="/model-providers" class="nav-link" aria-label="打开模型 Provider">
          <Settings2 :size="16" aria-hidden="true" />
          <span>模型配置</span>
        </RouterLink>
        <RouterLink to="/evaluations" class="nav-link" aria-label="打开评估实验中心">
          <FlaskConical :size="16" aria-hidden="true" />
          <span>评估实验</span>
        </RouterLink>
      </nav>

      <button
        ref="searchTrigger"
        class="search-trigger"
        type="button"
        aria-label="查找当前页面功能"
        aria-haspopup="dialog"
        :aria-expanded="paletteOpen"
        @click="paletteOpen = true"
      >
        <Search :size="16" aria-hidden="true" />
        <span>查找</span>
        <kbd>Ctrl K</kbd>
      </button>

    </div>

    <CommandPalette
      :open="paletteOpen"
      :commands="commands"
      @close="handlePaletteClose"
      @select="handleSelect"
    />
  </header>
</template>

<style scoped lang="scss">
.workspace-header {
  position: fixed;
  inset: 0 auto 0 0;
  z-index: var(--z-sticky);
  width: var(--workspace-rail);
  border-right: var(--rule-thin) solid var(--color-rule);
  background: var(--color-surface);
}
.header-inner {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: var(--space-md) var(--space-sm);
}
.brand {
  display: flex;
  align-items: center;
  gap: var(--space-sm);
  min-height: 2.75rem;
  padding-inline: var(--space-xs);
  color: var(--color-ink);
  text-decoration: none;
}
.brand-mark {
  display: grid;
  width: 2rem;
  height: 2rem;
  place-items: center;
  border-radius: var(--radius-control);
  color: var(--color-accent-ink);
  background: var(--color-accent);
  font-family: var(--font-mono);
  font-size: var(--text-sm);
  font-weight: 700;
}
.brand strong { font-size: var(--text-base); font-weight: 650; }
.header-links {
  display: flex;
  flex: 1;
  order: 2;
  flex-direction: column;
  gap: var(--space-2xs);
  min-height: 0;
  margin-top: var(--space-lg);
  overflow-y: auto;
}
.nav-link {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: var(--space-sm);
  min-height: 2.25rem;
  padding: var(--space-2xs) var(--space-sm);
  border-radius: var(--radius-control);
  color: var(--color-muted);
  font-size: var(--text-sm);
  font-weight: 500;
  text-decoration: none;
  white-space: nowrap;
  transition: background-color var(--dur-short) var(--ease-out), color var(--dur-short) var(--ease-out);
}
.nav-secondary-start { margin-top: auto; }
.nav-link.router-link-exact-active,
.nav-link[aria-current="page"] {
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  font-weight: 650;
}
.nav-link svg { flex: 0 0 auto; transition: transform 180ms var(--ease-out); }
.nav-link:hover svg { transform: translateX(2px); }
.search-trigger {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: var(--space-xs);
  min-height: 2.25rem;
  width: 100%;
  order: 1;
  margin-top: var(--space-lg);
  padding-inline: var(--space-sm);
  border: var(--rule-thin) solid var(--color-rule);
  border-radius: var(--radius-control);
  color: var(--color-muted);
  background: var(--color-paper);
  text-align: left;
  font-size: var(--text-sm);
}
.search-trigger kbd {
  margin-left: auto;
  padding: var(--space-3xs) var(--space-2xs);
  border: var(--rule-thin) solid var(--color-rule);
  border-radius: var(--space-2xs);
  background: var(--color-surface);
  font-family: var(--font-body);
  font-size: var(--text-xs);
}
@media (hover: hover) and (pointer: fine) {
  .nav-link:hover, .search-trigger:hover { color: var(--color-ink); background: var(--color-paper-2); }
  .nav-link[aria-current="page"]:hover { color: var(--color-accent-strong); background: var(--color-accent-soft); }
}
@media (max-width: 68rem) {
  .workspace-header { position: sticky; inset: 0 0 auto; width: 100%; border-right: 0; border-bottom: var(--rule-thin) solid var(--color-rule); }
  .header-inner { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: var(--space-xs); padding: var(--space-sm) var(--space-lg) 0; }
  .brand { min-height: 2.5rem; padding: 0; }
  .header-links { grid-column: 1 / -1; grid-row: 2; flex-direction: row; gap: var(--space-2xs); margin-top: var(--space-xs); padding-bottom: var(--space-xs); overflow-x: auto; }
  .nav-secondary-start { margin-top: 0; margin-left: var(--space-md); }
  .nav-link { min-height: 2.75rem; padding-inline: var(--space-sm); }
  .search-trigger { grid-column: 2; grid-row: 1; order: 0; width: 2.75rem; min-height: 2.75rem; margin-top: 0; padding: 0; justify-content: center; }
  .search-trigger span, .search-trigger kbd { display: none; }
}
@media (max-width: 42rem) {
  .header-inner { padding-inline: var(--space-md); }
  .nav-link { gap: var(--space-xs); }
  .brand strong { font-size: var(--text-sm); }
}
</style>
