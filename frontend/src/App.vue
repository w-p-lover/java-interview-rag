<script setup lang="ts">
import { computed } from "vue";
import { useRoute } from "vue-router";
import WorkspaceHeader from "@/components/WorkspaceHeader.vue";
const route = useRoute();
const sections = [
  ["/observability", "observability"], ["/model-providers", "model-providers"],
  ["/evaluations", "evaluations"], ["/question-bank", "question-bank"],
  ["/interview", "interview"], ["/review", "review"], ["/resumes", "resumes"], ["/answer", "answer"],
] as const;
const workspaceMode = computed(() => sections.find(([path]) => route.path.startsWith(path))?.[1] ?? "knowledge");
function focusWorkspace(): void {
  document.querySelector<HTMLElement>('main[tabindex="-1"]')?.focus({ preventScroll: true });
}
</script>

<template>
  <div class="app-shell">
    <WorkspaceHeader :mode="workspaceMode" />
    <RouterView v-slot="{ Component, route: currentRoute }">
      <Transition name="workspace-page" mode="out-in" @after-enter="focusWorkspace">
        <component :is="Component" :key="currentRoute.path" />
      </Transition>
    </RouterView>
  </div>
</template>

<style scoped>
.app-shell { min-height: 100dvh; }
.workspace-page-enter-active, .workspace-page-leave-active { transition: opacity 120ms var(--ease-out); }
.workspace-page-enter-from, .workspace-page-leave-to { opacity: 0; }
@media (prefers-reduced-motion: reduce) { .workspace-page-enter-active, .workspace-page-leave-active { transition: none; } }
</style>
