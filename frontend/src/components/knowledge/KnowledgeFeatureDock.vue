<script setup lang="ts">
import { BookOpenCheck, FileSearch, LibraryBig } from "@lucide/vue";
</script>

<template>
  <nav class="feature-dock" aria-label="资料库相关功能">
    <RouterLink :to="{ path: '/answer', query: { mode: 'catalog' } }">
      <LibraryBig :size="16" aria-hidden="true" /><span>浏览资料</span>
    </RouterLink>
    <RouterLink :to="{ path: '/answer', query: { mode: 'search' } }">
      <FileSearch :size="16" aria-hidden="true" /><span>查找原文</span>
    </RouterLink>
    <RouterLink to="/interview">
      <BookOpenCheck :size="16" aria-hidden="true" /><span>模拟面试</span>
    </RouterLink>
  </nav>
</template>

<style scoped lang="scss">
.feature-dock { display: flex; flex-wrap: wrap; gap: var(--space-xs); }
.feature-dock a {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: var(--space-xs);
  min-height: 2.5rem;
  padding: var(--space-xs) var(--space-sm);
  border: var(--rule-thin) solid var(--color-rule);
  border-radius: var(--radius-control);
  color: var(--color-ink-2);
  background: var(--color-surface);
  font-size: var(--text-sm);
  text-decoration: none;
  white-space: nowrap;
  transition: background-color var(--dur-short) var(--ease-out), color var(--dur-short) var(--ease-out);
}
@media (hover: hover) and (pointer: fine) {
  .feature-dock a:hover { color: var(--color-accent-strong); background: var(--color-accent-soft); }
}
@media (max-width: 42rem) {
  .feature-dock { gap: var(--space-xs); }
  .feature-dock a { min-height: 2.75rem; padding-inline: var(--space-xs); }
}
</style>
