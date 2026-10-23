<script setup lang="ts">
import { nextTick, useTemplateRef, watch } from "vue";
import { X } from "@lucide/vue";
const props = defineProps<{ open: boolean; title: string }>();
const emit = defineEmits<{ close: [] }>();
const dialog = useTemplateRef<HTMLDialogElement>("drawer");
watch(() => props.open, async open => {
  await nextTick();
  if (open && !dialog.value?.open) dialog.value?.showModal();
  else if (!open && dialog.value?.open) dialog.value.close();
}, { immediate: true });
</script>

<template>
  <dialog ref="drawer" class="workspace-drawer" aria-labelledby="drawer-title" @cancel.prevent="emit('close')" @click.self="emit('close')">
    <section class="drawer-sheet">
      <header class="drawer-heading"><h2 id="drawer-title">{{ title }}</h2><button type="button" aria-label="关闭导入面板" autofocus @click="emit('close')"><X :size="20" aria-hidden="true" /></button></header>
      <div class="drawer-body"><slot /></div>
    </section>
  </dialog>
</template>

<style scoped>
.workspace-drawer { inset: 0; width: 100%; max-width: none; height: 100dvh; max-height: none; padding: 0; margin: 0; border: 0; background: transparent; color: var(--color-ink); overflow: hidden; }
.workspace-drawer::backdrop { background: var(--color-overlay); }
.drawer-sheet { display: flex; flex-direction: column; width: min(36rem, 100%); height: 100%; margin-left: auto; background: var(--color-surface); border-left: 1px solid var(--color-rule); }
.drawer-heading { display: flex; align-items: center; justify-content: space-between; padding: var(--space-md) var(--space-lg); border-bottom: 1px solid var(--color-rule); }
.drawer-heading h2 { margin: 0; font-size: var(--text-md); }
.drawer-heading button { display: grid; place-items: center; width: 2.75rem; height: 2.75rem; border: 0; border-radius: var(--radius-control); background: var(--color-paper); }
.drawer-body { padding: var(--space-lg); overflow-y: auto; flex: 1; }
.workspace-drawer[open] .drawer-sheet { animation: drawer-in 240ms var(--ease-out); }
.workspace-drawer[open]::backdrop { animation: backdrop-in 180ms var(--ease-out); }
@keyframes drawer-in { from { transform: translateX(100%); } }
@keyframes backdrop-in { from { opacity: 0; } }
@media (prefers-reduced-motion: reduce) { .workspace-drawer[open] .drawer-sheet, .workspace-drawer[open]::backdrop { animation: none; } }
</style>
