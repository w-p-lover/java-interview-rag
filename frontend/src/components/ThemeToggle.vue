<script setup lang="ts">
import { ref } from "vue";
import { Moon, Sun } from "@lucide/vue";

const theme = ref(document.documentElement.dataset.theme === "dark" ? "dark" : "light");
function toggleTheme(): void {
  theme.value = theme.value === "light" ? "dark" : "light";
  document.documentElement.dataset.theme = theme.value;
  try {
    localStorage.setItem("java-interview-theme", theme.value);
  } catch { /* 存储不可用时，当前页面仍正常切换。 */ }
}
</script>

<template>
  <button class="theme-toggle" type="button" :aria-label="theme === 'light' ? '切换到深色主题' : '切换到浅色主题'" @click="toggleTheme">
    <Sun v-if="theme === 'light'" :size="16" aria-hidden="true" />
    <Moon v-else :size="16" aria-hidden="true" />
    <span>{{ theme === "light" ? "浅色" : "深色" }}</span>
  </button>
</template>

<style scoped>
.theme-toggle { display: inline-flex; align-items: center; justify-content: center; gap: 7px; flex-shrink: 0; min-height: 34px; padding: 5px 10px; border: 1px solid var(--color-muted); border-radius: 7px; color: var(--color-ink); background: var(--color-paper-2); font-size: 13px; transition: background-color 180ms var(--ease-out); }
.theme-toggle:hover { background: var(--color-paper-2); }
@media (max-width: 30rem) { .theme-toggle { width: 44px; min-height: 44px; padding: 0; } .theme-toggle span { display: none; } }
</style>
