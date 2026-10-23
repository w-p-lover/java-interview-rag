<script setup lang="ts">
import { computed, useTemplateRef, watch } from "vue";
import { PanelLeft, ChevronRight } from "@lucide/vue";
import { useRoute } from "vue-router";
import WorkspaceHeader from "@/components/WorkspaceHeader.vue";
import ThemeToggle from "@/components/ThemeToggle.vue";
const route = useRoute();
const workspaceScroll = useTemplateRef<HTMLElement>("workspaceScroll");
watch(() => route.path, () => workspaceScroll.value?.scrollTo({ top: 0 }), { flush: "post" });
const sections = [
  ["/observability", "observability"], ["/model-providers", "model-providers"],
  ["/evaluations", "evaluations"], ["/question-bank", "question-bank"],
  ["/interview", "interview"], ["/review", "review"], ["/resumes", "resumes"], ["/answer", "answer"],
] as const;
const workspaceMode = computed(() => sections.find(([path]) => route.path.startsWith(path))?.[1] ?? "knowledge");
const pageName = computed(() => ({ knowledge: "资料库", answer: "知识问答", interview: "面试训练", "question-bank": "知识题库", review: "复习中心", resumes: "简历中心", observability: "运行观测", "model-providers": "模型配置", evaluations: "评估实验" })[workspaceMode.value]);
function focusWorkspace(): void {
  document.querySelector<HTMLElement>('main[tabindex="-1"]')?.focus({ preventScroll: true });
}
</script>

<template>
  <div class="app-shell">
    <WorkspaceHeader :mode="workspaceMode" />
    <div class="app-content">
      <div class="workspace-topbar" aria-label="当前位置"><PanelLeft :size="17" aria-hidden="true" /><span class="topbar-divider"></span><RouterLink to="/">Java 面试台</RouterLink><ChevronRight :size="13" aria-hidden="true" /><span class="current-page">{{ pageName }}</span><ThemeToggle /></div>
      <div ref="workspaceScroll" class="workspace-scroll">
        <RouterView v-slot="{ Component, route: currentRoute }">
          <Transition name="workspace-page" mode="out-in" @after-enter="focusWorkspace">
            <component :is="Component" :key="currentRoute.path" />
          </Transition>
        </RouterView>
      </div>
    </div>
  </div>
</template>

<style scoped>
.app-shell { display: grid; grid-template-columns: var(--workspace-rail) minmax(0, 1fr); grid-template-rows: minmax(0, 1fr); align-items: stretch; gap: 20px; max-width: 1560px; height: 100dvh; min-height: 0; margin-inline: auto; padding: 24px; }
.app-content { position: relative; isolation: isolate; display: flex; flex-direction: column; min-width: 0; min-height: 0; overflow: clip; border: 1px solid var(--color-rule-2); border-radius: 12px; background: var(--color-surface); }
.app-content::before { content: ""; position: absolute; z-index: -1; inset: 0 0 auto; height: 310px; border-radius: inherit; pointer-events: none; opacity: var(--scene-heading-opacity); background-image: linear-gradient(to bottom, transparent 20%, var(--color-surface) 100%), linear-gradient(to right, var(--color-surface) 8%, transparent 78%), var(--scene-image); background-size: cover; background-position: center 44%; }
.workspace-scroll { flex: 1; min-height: 0; overflow-x: hidden; overflow-y: auto; scrollbar-gutter: stable; overscroll-behavior-y: contain; }
.workspace-topbar { flex-shrink: 0; display: flex; align-items: center; gap: 12px; min-height: 56px; padding: 0 24px; border-bottom: 1px solid var(--color-rule); color: var(--color-muted); font-size: 13px; background: var(--color-surface); border-radius: 12px 12px 0 0; }
.workspace-topbar > svg:first-child { color: var(--color-ink-2); }
.workspace-topbar a { color: var(--color-muted); text-decoration: none; }
.workspace-topbar .current-page { color: var(--color-ink); }
.workspace-topbar :deep(.theme-toggle) { margin-left: auto; }
.topbar-divider { width: 1px; height: 16px; background: var(--color-rule); margin-right: 4px; }
.workspace-page-enter-active, .workspace-page-leave-active { transition: opacity 140ms var(--ease-out), transform 180ms var(--ease-out); }
.workspace-page-enter-from { opacity: 0; transform: translateY(5px); }
.workspace-page-leave-to { opacity: 0; }
@media (max-width: 60rem) { .app-shell { display: flex; flex-direction: column; gap: 0; padding: 12px; } .app-content { flex: 1; } .workspace-topbar { padding-inline: 20px; min-height: 48px; } }
@media (max-width: 40rem) { .app-shell { padding: 0; } .app-content { border-inline: 0; border-radius: 0; } .workspace-topbar { padding-inline: 20px; } }
@media (prefers-reduced-motion: reduce) { .workspace-page-enter-active, .workspace-page-leave-active { transition: none; } }
</style>
