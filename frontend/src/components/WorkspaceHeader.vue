<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, shallowRef, useTemplateRef, watch } from "vue";
import { Activity, BookOpen, BookOpenCheck, Database, FileUser, FlaskConical, ListChecks, MessageCircleQuestion, Search, Settings2 } from "@lucide/vue";

import CommandPalette, { type WorkspaceCommand } from "@/components/CommandPalette.vue";

const paletteOpen = shallowRef(false);
const navigation = useTemplateRef<HTMLElement>("navigation");
const indicator = shallowRef<{ width: string; height: string; transform: string } | null>(null);
let navigationObserver: ResizeObserver | undefined;
function updateIndicator(): void {
  const link = navigation.value?.querySelector<HTMLElement>('[aria-current="page"]');
  if (!link) { indicator.value = null; return; }
  indicator.value = { width: `${link.offsetWidth}px`, height: `${link.offsetHeight}px`, transform: `translate(${link.offsetLeft}px, ${link.offsetTop}px)` };
}
const searchTrigger = useTemplateRef<HTMLButtonElement>("searchTrigger");

const props = withDefaults(defineProps<{
  mode?: "knowledge" | "answer" | "interview" | "question-bank" | "review" | "resumes" | "observability" | "model-providers" | "evaluations";
}>(), {
  mode: "knowledge",
});

watch(() => props.mode, async () => { await nextTick(); updateIndicator(); });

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
  destination?.dispatchEvent(new CustomEvent("workspace-reveal", { bubbles: true }));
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
  navigationObserver = new ResizeObserver(updateIndicator);
  if (navigation.value) navigationObserver.observe(navigation.value);
  updateIndicator();
});

onUnmounted(() => {
  window.removeEventListener("keydown", handleGlobalShortcut);
  navigationObserver?.disconnect();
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

      <nav ref="navigation" class="header-links" :class="{ 'has-indicator': indicator }" aria-label="工作台导航">
        <span v-if="indicator" class="nav-indicator" :style="indicator" aria-hidden="true"></span>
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
.workspace-header { position: sticky; top: 24px; height: calc(100dvh - 48px); min-height: 580px; }
.header-inner { display: flex; flex-direction: column; height: 100%; padding: 0 10px 10px; border: 1px solid var(--color-rule); border-radius: 12px; background: var(--rail-surface); }
.brand { display: flex; align-items: center; gap: 10px; min-height: 56px; padding: 0 8px; color: var(--color-ink); text-decoration: none; }
.brand-mark { display: grid; width: 32px; height: 32px; place-items: center; border-radius: 8px; color: var(--color-accent-ink); background: var(--color-accent); font: 700 13px var(--font-mono); }
.brand strong { font-size: 16px; font-weight: 650; }
.header-links { position: relative; isolation: isolate; display: flex; flex: 1; order: 2; flex-direction: column; gap: 6px; min-height: 0; margin-top: 22px; overflow-y: auto; }
.nav-link { position: relative; z-index: 1; display: flex; align-items: center; flex-shrink: 0; gap: 12px; min-height: 42px; padding: 8px 12px; border: 1px solid transparent; border-radius: 8px; color: var(--color-ink-2); font-size: 14px; text-decoration: none; white-space: nowrap; transition: background 180ms, box-shadow 180ms; }
.nav-link svg { flex-shrink: 0; transition: transform 180ms var(--ease-out); }
.nav-link:nth-of-type(1) svg { color: var(--color-purple); }
.nav-link:nth-of-type(2) svg { color: var(--color-teal); }
.nav-link:nth-of-type(3) svg { color: var(--color-blue); }
.nav-link:nth-of-type(4) svg { color: var(--color-amber); }
.nav-link:nth-of-type(5) svg { color: var(--color-green); }
.nav-link:nth-of-type(6) svg { color: var(--color-rose); }
.nav-secondary-start { margin-top: 32px; border-top-color: var(--color-rule); padding-top: 18px; min-height: 58px; }
.nav-link.router-link-exact-active, .nav-link[aria-current="page"] { background: var(--color-surface); border-color: var(--color-rule); color: var(--color-ink); box-shadow: 0 2px 4px #20212404; font-weight: 600; }
.nav-link:hover { background: var(--color-paper-3); }
.nav-link:hover svg { transform: translateX(2px); }
.search-trigger { display: flex; align-items: center; gap: 10px; order: 1; min-height: 38px; margin-top: 24px; padding: 8px 12px; border: 1px solid transparent; border-radius: 8px; background: transparent; color: var(--color-muted); text-align: left; font-size: 14px; }
.search-trigger:hover { border-color: var(--color-rule); background: var(--color-surface); }
.search-trigger kbd { margin-left: auto; padding: 0 5px; border: 1px solid var(--color-rule); border-radius: 4px; font: 10px var(--font-body); background: var(--color-paper-2); }
.nav-indicator { position: absolute; left: 0; top: 0; pointer-events: none; border: 1px solid var(--color-rule-2); border-radius: 8px; background: var(--color-surface); transition: transform 260ms var(--ease-out), width 260ms var(--ease-out), height 260ms var(--ease-out); }
.has-indicator .nav-link[aria-current="page"] { background: transparent; border-color: transparent; box-shadow: none; }
@media (prefers-reduced-motion: reduce) { .nav-indicator, .nav-link, .nav-link svg { transition: none; } }
@media (max-width: 60rem) {
 .workspace-header { position: relative; top: 0; height: auto; min-height: 0; margin-bottom: 12px; }
 .header-inner { display: grid; grid-template-columns: 1fr auto; padding: 0 4px; }
 .brand { min-height: 48px; padding-left: 4px; }
 .search-trigger { grid-column: 2; grid-row: 1; margin: 0; min-height: 38px; align-self: center; }
 .header-links { grid-column: 1 / -1; flex-direction: row; margin-top: 8px; gap: 4px; padding-bottom: 2px; overflow-x: auto; scrollbar-width: none; }
 .header-links::-webkit-scrollbar { display: none; }
 .nav-link { min-height: 40px; padding: 8px 12px; gap: 8px; }
 .nav-secondary-start { margin: 0 0 0 12px; border-top-color: transparent; border-left-color: var(--color-rule); }
}
@media (max-width: 40rem) { .workspace-header { padding: 8px 12px 0; } .search-trigger kbd { display: none; } .brand strong { font-size: 15px; } }
</style>
