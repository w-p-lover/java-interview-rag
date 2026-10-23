<script setup lang="ts">
import { shallowRef } from "vue";
import RetrievalExperimentPanel from "@/components/evaluation/RetrievalExperimentPanel.vue";
import AnswerExperimentPanel from "@/components/evaluation/AnswerExperimentPanel.vue";
import ScoreStabilityPanel from "@/components/evaluation/ScoreStabilityPanel.vue";

const activePanel = shallowRef("retrieval");
</script>

<template>
  <main id="main-content" class="evaluation-workspace" tabindex="-1" @workspace-reveal="activePanel = 'retrieval'">
    <nav class="experiment-tabs" aria-label="实验类型">
      <button type="button" :aria-pressed="activePanel === 'retrieval'" @click="activePanel = 'retrieval'">检索实验</button>
      <button type="button" :aria-pressed="activePanel === 'answer'" @click="activePanel = 'answer'">回答实验</button>
      <button type="button" :aria-pressed="activePanel === 'stability'" @click="activePanel = 'stability'">评分稳定性</button>
    </nav>
    <div v-show="activePanel === 'retrieval'"><RetrievalExperimentPanel /></div>
    <div v-show="activePanel === 'answer'"><AnswerExperimentPanel /></div>
    <div v-show="activePanel === 'stability'"><ScoreStabilityPanel /></div>
  </main>
</template>

<style scoped>
.experiment-tabs { display: flex; gap: 8px; margin-bottom: 28px; border-bottom: 1px solid var(--color-rule); }
.experiment-tabs button { padding: 10px 16px 14px; border: 0; border-bottom: 2px solid transparent; background: transparent; color: var(--color-muted); font-size: 12px; }
.experiment-tabs button[aria-pressed="true"] { border-bottom-color: var(--color-ink); color: var(--color-ink); font-weight: 600; }
</style>
