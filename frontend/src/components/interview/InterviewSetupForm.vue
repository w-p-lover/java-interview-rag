<script setup lang="ts">
import {
  BriefcaseBusiness,
  CheckCircle2,
  FlaskConical,
  Play,
  SlidersHorizontal,
} from "@lucide/vue";
import { computed, nextTick, onMounted, reactive, shallowRef, watch } from "vue";

import type {
  InterviewQuestionDraftPayload,
  InterviewDifficulty,
  InterviewSkill,
  InterviewSessionCreatePayload,
  ProjectDeepDiveSessionStartPayload,
} from "@/api/interview";
import { getResumeDetail, listResumes } from "@/api/resumeCenter";
import { resolveApiError } from "@/api/request";
import InterviewQuestionDraftPanel from "@/components/interview/InterviewQuestionDraftPanel.vue";
import InterviewTextFileField from "@/components/interview/InterviewTextFileField.vue";
import ProjectDeepDivePanel from "@/components/interview/ProjectDeepDivePanel.vue";
import ResumeJobMatchPanel from "@/components/interview/ResumeJobMatchPanel.vue";
import ResumeEvidenceAuditPanel from "@/components/interview/ResumeEvidenceAuditPanel.vue";
import ResumeExpressionCoachPanel from "@/components/interview/ResumeExpressionCoachPanel.vue";
import { useInterviewQuestionDraft } from "@/composables/useInterviewQuestionDraft";
import { useResumeEvidenceAudit } from "@/composables/useResumeEvidenceAudit";
import {
  INTERVIEW_DEMO_JOB_DESCRIPTION,
  INTERVIEW_DEMO_RESUME,
  INTERVIEW_DEMO_TARGET_ROLE,
} from "@/data/interviewDemo";

const setupStep = shallowRef<"materials" | "settings">("materials");
async function changeStep(step: "materials" | "settings"): Promise<void> {
  setupStep.value = step;
  await nextTick();
  document.getElementById("interview-setup")?.scrollIntoView({ block: "start" });
  document.getElementById(step === "materials" ? "materials-title" : "settings-title")?.focus({ preventScroll: true });
}

const props = defineProps<{
  busy: boolean;
}>();

const emit = defineEmits<{
  start: [payload: InterviewSessionCreatePayload];
  startProjectDeepDive: [payload: ProjectDeepDiveSessionStartPayload];
}>();

interface InterviewSetupFormData {
  targetRole: string;
  resumeText: string;
  jobDescription: string;
  initialQuestionCount: number;
  maxQuestionCount: number;
  skill: InterviewSkill;
  difficulty: InterviewDifficulty;
  resumeVersionId: string;
}

const form = reactive<InterviewSetupFormData>({
  targetRole: "Java 后端开发工程师",
  resumeText: "",
  jobDescription: "",
  initialQuestionCount: 5,
  maxQuestionCount: 8,
  skill: "JAVA_CORE",
  difficulty: "INTERMEDIATE",
  resumeVersionId: "",
});

const savedResumeOptions = shallowRef<Array<{ id: string; label: string }>>([]);
const savedResumesError = shallowRef("");

const {
  result: auditResult,
  loading: auditLoading,
  error: auditError,
  canAudit,
  isStale: auditStale,
  audit: runResumeAudit,
} = useResumeEvidenceAudit(
  () => form.resumeText,
  () => form.resumeVersionId,
);

const {
  draft: interviewDraft,
  preparation: interviewPreparation,
  generation: questionGeneration,
  loading: draftLoading,
  replacingQuestionIndex,
  busy: draftBusy,
  error: draftError,
  canConfirm: canConfirmDraft,
  generate: generateDraft,
  replaceQuestion,
  invalidateIfChanged: invalidateDraftIfChanged,
  updateQuestion,
  updateObjective,
  removeQuestion,
  createSessionPayload,
  clear: clearDraft,
} = useInterviewQuestionDraft();

const initialQuestionOptions = [3, 4, 5, 6, 7, 8];
const skillOptions: Array<{ value: InterviewSkill; label: string }> = [
  { value: "JAVA_CORE", label: "Java 核心" },
  { value: "SPRING", label: "Spring" },
  { value: "DATABASE", label: "数据库" },
  { value: "SYSTEM_DESIGN", label: "系统设计" },
  { value: "RAG_AI", label: "RAG / AI" },
];
const difficultyOptions: Array<{ value: InterviewDifficulty; label: string }> = [
  { value: "BASIC", label: "基础" },
  { value: "INTERMEDIATE", label: "进阶" },
  { value: "ADVANCED", label: "高级场景" },
];
const canStart = computed(() => Boolean(form.targetRole.trim() && form.resumeText.trim()));
const interactionBusy = computed(() => props.busy || auditLoading.value || draftBusy.value);
const maxQuestionOptions = computed(() =>
  Array.from({ length: 13 - form.initialQuestionCount }, (_, index) => form.initialQuestionCount + index),
);
const demoLoaded = computed(() => form.targetRole === INTERVIEW_DEMO_TARGET_ROLE
  && form.resumeText === INTERVIEW_DEMO_RESUME
  && form.jobDescription === INTERVIEW_DEMO_JOB_DESCRIPTION);

watch(
  () => form.initialQuestionCount,
  (count) => {
    if (form.maxQuestionCount < count) {
      form.maxQuestionCount = count;
    }
  },
);

watch(
  () => [
    form.targetRole,
    form.resumeText,
    form.jobDescription,
    form.initialQuestionCount,
    form.maxQuestionCount,
    form.skill,
    form.difficulty,
  ] as const,
  () => invalidateDraftIfChanged(toDraftPayload()),
);

function handleSubmit(): void {
  if (setupStep.value === "materials") {
    void changeStep("settings");
    return;
  }
  if (!canStart.value || interactionBusy.value) {
    return;
  }

  void generateDraft(toDraftPayload(), toDraftPayload, false);
}

function handleRegenerate(): void {
  if (!canStart.value || interactionBusy.value) {
    return;
  }
  void generateDraft(toDraftPayload(), toDraftPayload, true);
}

function toDraftPayload(): InterviewQuestionDraftPayload {
  return {
    targetRole: form.targetRole.trim(),
    resumeText: form.resumeText.trim(),
    jobDescription: form.jobDescription?.trim() || undefined,
    questionCount: form.initialQuestionCount,
    maxQuestionCount: form.maxQuestionCount,
    skill: form.skill,
    difficulty: form.difficulty,
  };
}

function handleConfirmDraft(): void {
  if (props.busy) {
    return;
  }
  const payload = createSessionPayload(form.maxQuestionCount, form.resumeVersionId || undefined);
  if (payload) {
    emit("start", payload);
  }
}

function handleProjectDeepDiveStart(payload: ProjectDeepDiveSessionStartPayload): void {
  emit("startProjectDeepDive", payload);
}

function loadDemoMaterials(): void {
  const hasExistingMaterials = Boolean(form.resumeText.trim() || form.jobDescription.trim());
  if (hasExistingMaterials && !demoLoaded.value
    && !window.confirm("加载演示资料会替换当前简历和岗位描述，是否继续？")) {
    return;
  }
  form.targetRole = INTERVIEW_DEMO_TARGET_ROLE;
  form.resumeText = INTERVIEW_DEMO_RESUME;
  form.jobDescription = INTERVIEW_DEMO_JOB_DESCRIPTION;
  form.initialQuestionCount = 5;
  form.maxQuestionCount = 8;
  form.skill = "RAG_AI";
  form.difficulty = "INTERMEDIATE";
}

onMounted(async () => {
  try {
    const records = await listResumes();
    const details = await Promise.all(records.map((record) => getResumeDetail(record.id)));
    savedResumeOptions.value = details.flatMap((detail) => detail.versions.map((version) => ({
      id: version.id,
      label: `${detail.name} · v${version.versionNumber}${version.id === detail.currentVersionId ? "（当前）" : ""} · ${detail.targetRole}`,
    })));
  } catch (requestError) {
    savedResumesError.value = resolveApiError(requestError, "已保存简历版本暂时无法读取");
  }
});
</script>

<template>
  <form class="setup" @submit.prevent="handleSubmit">
    <p v-if="draftError" class="draft-error" role="alert">{{ draftError }}</p>
    <template v-if="!questionGeneration || !interviewPreparation">
      <header class="setup-heading"><h1>面试训练</h1></header>
      <div class="setup-wizard">
      <nav class="setup-steps" aria-label="面试准备步骤">
        <button type="button" :aria-current="setupStep === 'materials' ? 'step' : undefined" :disabled="interactionBusy" @click="changeStep('materials')"><span><CheckCircle2 v-if="canStart" :size="16" aria-hidden="true" /><template v-else>1</template></span>准备材料</button>
        <i aria-hidden="true"></i>
        <button type="button" :aria-current="setupStep === 'settings' ? 'step' : undefined" :disabled="interactionBusy" @click="changeStep('settings')"><span>2</span>本场设置</button>
        <i aria-hidden="true"></i><span class="pending-step"><span>3</span>确认题目</span>
      </nav>

      <div class="setup-layout">
      <section v-show="setupStep === 'materials'" class="materials" aria-labelledby="materials-title">
        <div class="section-heading-row">
          <div class="section-heading">
            <BriefcaseBusiness :size="18" aria-hidden="true" />
            <h2 id="materials-title" tabindex="-1">面试材料</h2>
          </div>
          <button
            type="button"
            class="demo-action"
            :disabled="interactionBusy"
            @click="loadDemoMaterials"
          >
            <FlaskConical :size="16" aria-hidden="true" />
            <span>{{ demoLoaded ? "演示资料已加载" : "加载脱敏演示资料" }}</span>
          </button>
        </div>

      <label class="role-field">
        <span>目标岗位</span>
        <input
          v-model="form.targetRole"
          type="text"
          maxlength="100"
          required
          :disabled="interactionBusy"
          autocomplete="organization-title"
          placeholder="例如：Java AI 应用开发工程师"
        />
      </label>

        <p v-if="demoLoaded" class="demo-note" role="status">
          已填入虚构的简历和岗位描述；点击“检查简历证据”后可继续体验岗位匹配、表达教练和项目深挖。
        </p>

        <div class="material-files">
        <InterviewTextFileField
          v-model="form.resumeText"
          input-id="resume"
          shared-hint-id="interview-material-hint"
          label="简历"
          :rows="10"
          :max-length="50000"
          placeholder="粘贴简历中的技能、项目和工作经历。"
          :busy="interactionBusy"
        />

        <InterviewTextFileField
          v-model="form.jobDescription"
          input-id="job-description"
          shared-hint-id="interview-material-hint"
          label="岗位描述"
          optional
          :rows="5"
          :max-length="30000"
          placeholder="粘贴岗位要求，让题目更贴近目标岗位。"
          :busy="interactionBusy"
        />

        </div>

        <p id="interview-material-hint" class="material-hint">文件只用于本场面试；扫描版 PDF 和 DOCX 暂不支持。</p>

        <details class="preparation-tools">
          <summary>简历分析与项目深挖</summary>
          <div class="preparation-tools-content">
            <ResumeEvidenceAuditPanel
              :result="auditResult"
              :loading="auditLoading"
              :error="auditError"
              :can-audit="canAudit"
              :stale="auditStale"
              @audit="runResumeAudit"
            />

            <ResumeExpressionCoachPanel
              :target-role="form.targetRole"
              :audit-result="auditStale ? null : auditResult"
              :resume-version-id="form.resumeVersionId"
            />

            <ResumeJobMatchPanel
              :target-role="form.targetRole"
              :job-description="form.jobDescription"
              :audit-result="auditStale ? null : auditResult"
              :resume-version-id="form.resumeVersionId"
            />

            <ProjectDeepDivePanel
              :audit-result="auditStale ? null : auditResult"
              :target-role="form.targetRole"
              :resume-version-id="form.resumeVersionId"
              :busy="interactionBusy"
              @start="handleProjectDeepDiveStart"
            />
          </div>
        </details>
        <div class="step-actions"><button type="button" class="shimmer-action" :disabled="interactionBusy" @click="changeStep('settings')">本场设置 →</button></div>
      </section>

      <aside v-show="setupStep === 'settings'" class="settings" aria-labelledby="settings-title">
        <div class="settings-heading">
          <SlidersHorizontal :size="18" aria-hidden="true" />
          <h2 id="settings-title" tabindex="-1">本场设置</h2>
        </div>

        <div class="count-grid">
          <label>
            <span>技术方向</span>
            <select v-model="form.skill" :disabled="interactionBusy">
              <option v-for="option in skillOptions" :key="option.value" :value="option.value">
                {{ option.label }}
              </option>
            </select>
          </label>
          <label>
            <span>难度</span>
            <select v-model="form.difficulty" :disabled="interactionBusy">
              <option
                v-for="option in difficultyOptions"
                :key="option.value"
                :value="option.value"
              >
                {{ option.label }}
              </option>
            </select>
          </label>
          <label>
            <span>首轮题数</span>
            <select v-model="form.initialQuestionCount" :disabled="interactionBusy">
              <option v-for="count in initialQuestionOptions" :key="count" :value="count">
                {{ count }} 道
              </option>
            </select>
          </label>
          <label>
            <span>最多题数</span>
            <select v-model="form.maxQuestionCount" :disabled="interactionBusy">
              <option v-for="count in maxQuestionOptions" :key="count" :value="count">
                {{ count }} 道
              </option>
            </select>
          </label>
        </div>

        <label class="resume-binding">
          <span>绑定简历版本</span>
          <select v-model="form.resumeVersionId" :disabled="interactionBusy || !savedResumeOptions.length">
            <option value="">不绑定已保存版本</option>
            <option v-for="option in savedResumeOptions" :key="option.id" :value="option.id">
              {{ option.label }}
            </option>
          </select>
        </label>
        <p v-if="savedResumesError" class="settings-note settings-error" role="status">
          {{ savedResumesError }}
        </p>
        <p v-else-if="savedResumeOptions.length" class="settings-note">
          分析成功结果与本场会话都会关联该版本；简历正文仍以当前输入框为准。
        </p>

        <div class="setup-summary"><span>目标岗位</span><strong>{{ form.targetRole || '尚未填写' }}</strong><span>面试材料</span><strong>{{ form.resumeText.trim() ? '简历已准备' : '缺少简历' }}{{ form.jobDescription.trim() ? ' · 含岗位描述' : '' }}</strong></div>
        <button type="button" class="back-to-materials" :disabled="interactionBusy" @click="changeStep('materials')">← 返回调整材料</button>

        <button
          type="submit"
          class="shimmer-action"
          :class="{ ready: canStart }"
          :disabled="interactionBusy || !canStart"
        >
          <Play :size="17" aria-hidden="true" />
          <span>{{ draftLoading ? "正在生成题目…" : (auditLoading ? "正在检查简历…" : "生成题目草稿") }}</span>
        </button>

        <p class="settings-note">
          {{ draftLoading ? "正在生成准备画像和首轮题目。" : (canStart ? "材料已就绪，可以生成题目。" : "上传简历后即可生成题目。") }}
        </p>
      </aside>
      </div>
      </div>
    </template>

    <InterviewQuestionDraftPanel
      v-else-if="interviewDraft"
      :preparation="interviewPreparation"
      :generation="questionGeneration"
      :draft-status="interviewDraft.status"
      :target-question-count="interviewDraft.targetQuestionCount"
      :actual-question-count="interviewDraft.actualQuestionCount"
      :unavailable-sources="interviewDraft.unavailableSources"
      :failure-message="interviewDraft.failureMessage"
      :reused="interviewDraft.reused"
      :replacing-question-index="replacingQuestionIndex"
      :busy="interactionBusy"
      :can-confirm="canConfirmDraft"
      @update-question="updateQuestion"
      @update-objective="updateObjective"
      @remove-question="removeQuestion"
      @replace-question="replaceQuestion"
      @regenerate="handleRegenerate"
      @cancel="clearDraft"
      @confirm="handleConfirmDraft"
    />
  </form>
</template>

<style scoped lang="scss">
.setup { display: grid; gap: 28px; width: 100%; scroll-margin-top: 24px; }
h1, h2, p { margin: 0; }
h1 { font-size: var(--text-2xl); }
.setup-wizard { background: var(--color-surface); display: grid; grid-template-columns: 164px minmax(0, 1fr); border: 1px solid var(--color-rule); border-radius: 10px; overflow: clip; }
.setup-steps { display: flex; flex-direction: column; align-items: stretch; gap: 12px; padding: 28px 20px; background: var(--color-paper); border-right: 1px solid var(--color-rule); }
.setup-steps button, .pending-step { display: flex; justify-content: start; align-items: center; gap: 10px; padding: 0; min-height: 38px; border: 0; background: transparent; color: var(--color-muted); font-size: 13px; white-space: nowrap; }
.setup-steps button > span, .pending-step > span { display: grid; place-items: center; flex-shrink: 0; width: 24px; height: 24px; border: 1px solid var(--color-rule-2); border-radius: 7px; background: var(--color-surface); color: var(--color-muted); font-size: 12px; }
.setup-steps button[aria-current="step"] { color: var(--color-ink); font-weight: 600; }
.setup-steps button[aria-current="step"] > span { color: var(--color-accent-ink); background: var(--color-ink); border-color: var(--color-ink); }
.setup-steps > i { height: 18px; width: 1px; margin: -12px 0 -12px 12px; background: var(--color-rule-2); }
.pending-step { opacity: .6; }
.setup-layout { min-width: 0; container-type: inline-size; }
.materials, .settings { display: grid; gap: 22px; padding: 28px; min-width: 0; animation: setup-reveal 200ms var(--ease-out); }
.section-heading-row, .section-heading, .settings-heading { display: flex; align-items: center; gap: 8px; }
.section-heading-row { justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.section-heading > svg { color: var(--color-blue); }
.settings-heading > svg { color: var(--color-purple); }
h2 { font-size: 16px; font-weight: 600; }
button { display: inline-flex; justify-content: center; align-items: center; gap: 8px; min-height: 38px; padding: 8px 16px; border: 1px solid var(--color-accent); border-radius: 7px; background: var(--color-accent); color: var(--color-accent-ink); font-weight: 500; font-size: 13px; }
.demo-action { padding: 6px 10px; min-height: 32px; border-color: var(--color-rule); color: var(--color-muted); background: var(--color-surface); font-size: 12px; }
.demo-action svg { color: var(--color-purple); }
.role-field, .count-grid label, .resume-binding { display: grid; gap: 8px; font-size: 13px; font-weight: 500; }
input, select { width: 100%; min-width: 0; min-height: 40px; padding: 8px 12px; border: 1px solid var(--color-rule-2); border-radius: 7px; background: var(--color-surface); color: var(--color-ink); font-size: 14px; font-weight: 400; }
.material-files { display: grid; gap: 22px; min-width: 0; align-items: start; }
.count-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 20px; }
.demo-note, .draft-error { padding: 12px; border-radius: 7px; background: var(--color-paper); color: var(--color-muted); font-size: 13px; }
.draft-error, .settings-error { color: var(--color-error); }
.material-hint { margin: 0; color: var(--color-muted); font-size: 13px; line-height: 1.7; }
.settings-note { color: var(--color-muted); font-size: 12px; line-height: 1.7; }
.preparation-tools { border-top: 1px solid var(--color-rule); padding-top: 16px; }
.preparation-tools summary { color: var(--color-muted); font-size: 13px; cursor: pointer; }
.preparation-tools-content { display: grid; gap: 20px; margin-top: 20px; }
.step-actions { display: flex; justify-content: end; border-top: 1px solid var(--color-rule); padding-top: 20px; }
.setup-summary { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 10px 20px; padding: 16px; border-radius: 7px; background: var(--color-paper); font-size: 13px; }
.setup-summary > span { color: var(--color-muted); }
.setup-summary strong { font-weight: 500; }
.back-to-materials { justify-self: start; padding: 0; color: var(--color-muted); background: transparent; border-color: transparent; }
@container (min-width: 600px) { .material-files { grid-template-columns: 1fr 1fr; } }
@keyframes setup-reveal { from { opacity: .5; transform: translateY(5px); } }
@media (max-width: 48rem) { .setup-wizard { grid-template-columns: 1fr; } .setup-steps { flex-direction: row; align-items: center; justify-content: space-between; gap: 4px; padding: 14px 18px; border-right: 0; border-bottom: 1px solid var(--color-rule); } .setup-steps > i { width: 12px; height: 1px; margin: 0; } .setup-steps button, .pending-step { font-size: 12px; gap: 6px; } .materials, .settings { padding: 22px 18px; } }
@media (max-width: 25rem) { .setup-steps { padding-inline: 10px; } .setup-steps > i { display: none; } .setup-steps button > span, .pending-step > span { width: 20px; height: 20px; } }
@media (prefers-reduced-motion: reduce) { .materials, .settings { animation: none; } }
@media (max-width: 48rem) {
  .setup-steps button, .pending-step, .demo-action { min-height: 44px; font-size: 13px; }
}
</style>
