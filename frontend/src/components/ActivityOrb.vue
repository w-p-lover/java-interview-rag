<script setup lang="ts">
withDefaults(defineProps<{ active?: boolean }>(), { active: false });
</script>

<template>
  <span class="activity-orb" :class="{ 'is-active': active }" aria-hidden="true"><span></span></span>
</template>

<style scoped>
.activity-orb { position: relative; display: inline-grid; flex-shrink: 0; place-items: center; width: 28px; height: 28px; overflow: hidden; border-radius: 50%; background: #e9e1f7; isolation: isolate; }
.activity-orb::before, .activity-orb::after { content: ""; position: absolute; inset: -25%; border-radius: 44% 56% 62% 38%; background: conic-gradient(from 40deg, #5b379e, #b1a0ec, #e9e1f7, #8d69cf, #5b379e); animation: orb-turn 12s linear infinite; }
.activity-orb::after { inset: 12%; background: radial-gradient(circle at 30% 25%, #ffffffd9, transparent 60%), conic-gradient(#9d81d7, #3d2373, #c8b8f0, #9d81d7); animation-direction: reverse; animation-duration: 9s; mix-blend-mode: soft-light; }
.activity-orb > span { position: absolute; inset: 0; z-index: 1; border-radius: inherit; box-shadow: inset -3px -3px 5px #34185d55, inset 2px 2px 4px #ffffffad; }
.is-active::before { animation-duration: 2.4s; }
.is-active::after { animation-duration: 1.8s; }
@keyframes orb-turn { to { transform: rotate(360deg); } }
@media (prefers-reduced-motion: reduce) { .activity-orb::before, .activity-orb::after { animation: none; } }
</style>
