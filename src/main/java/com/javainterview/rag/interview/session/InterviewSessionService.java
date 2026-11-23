package com.javainterview.rag.interview.session;

import com.javainterview.rag.interview.preparation.InterviewPreparationProfile;
import com.javainterview.rag.interview.question.InterviewQuestion;
import com.javainterview.rag.interview.evaluation.InterviewAnswerAssessment;
import com.javainterview.rag.interview.evaluation.InterviewAnswerEvaluator;

import java.time.LocalDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class InterviewSessionService {

    private static final int TARGET_ROLE_MAX_LENGTH = 100;
    private static final int ANSWER_MAX_LENGTH = 10_000;

    private final InterviewSessionStore store;
    private final InterviewAnswerEvaluator answerEvaluator;
    // 在调用模型前拦截本实例内同一会话的重叠提交，持久状态仍由版本条件保护。
    private final Set<String> submittingSessions = ConcurrentHashMap.newKeySet();

    public InterviewSessionService(InterviewSessionStore store, InterviewAnswerEvaluator answerEvaluator) {
        this.store = Objects.requireNonNull(store, "面试会话存储不能为空");
        this.answerEvaluator = Objects.requireNonNull(answerEvaluator, "回答评价器不能为空");
    }

    public InterviewSession start(String targetRole, InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions) {
        if (questions == null) {
            throw new IllegalArgumentException("面试题不能为空");
        }
        return start(targetRole, profile, questions, Math.max(questions.size(), 8));
    }

    public InterviewSession start(String targetRole, InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount) {
        if (questions == null) {
            throw new IllegalArgumentException("面试题不能为空");
        }
        return start(InterviewSessionMode.STANDARD, targetRole, profile, questions, maxQuestionCount,
                InterviewConfigurationSnapshot.legacy(
                        InterviewSessionMode.STANDARD, questions.size(), maxQuestionCount));
    }

    public InterviewSession start(String targetRole, InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount,
                                  InterviewConfigurationSnapshot configuration) {
        return start(InterviewSessionMode.STANDARD, targetRole, profile, questions,
                maxQuestionCount, configuration, null);
    }

    public InterviewSession start(String targetRole, InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount,
                                  InterviewConfigurationSnapshot configuration,
                                  String requestId) {
        String normalizedRequestId = requireText(requestId, 100,
                "创建请求 ID 不能为空", "创建请求 ID 不能超过 100 个字符");
        return start(InterviewSessionMode.STANDARD, targetRole, null, profile, questions,
                maxQuestionCount, configuration, normalizedRequestId);
    }

    public InterviewSession start(String targetRole, String resumeVersionId,
                                  InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount,
                                  InterviewConfigurationSnapshot configuration,
                                  String requestId) {
        String normalizedRequestId = requireText(requestId, 100,
                "创建请求 ID 不能为空", "创建请求 ID 不能超过 100 个字符");
        return start(InterviewSessionMode.STANDARD, targetRole, resumeVersionId, profile, questions,
                maxQuestionCount, configuration, normalizedRequestId);
    }

    public InterviewSession start(InterviewSessionMode mode, String targetRole,
                                  InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount) {
        if (questions == null) {
            throw new IllegalArgumentException("面试题不能为空");
        }
        return start(mode, targetRole, profile, questions, maxQuestionCount,
                InterviewConfigurationSnapshot.legacy(mode, questions.size(), maxQuestionCount), null);
    }

    public InterviewSession start(InterviewSessionMode mode, String targetRole,
                                  InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount,
                                  InterviewConfigurationSnapshot configuration) {
        return start(mode, targetRole, profile, questions, maxQuestionCount, configuration, null);
    }

    public InterviewSession start(InterviewSessionMode mode, String targetRole,
                                  InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount,
                                  InterviewConfigurationSnapshot configuration,
                                  String requestId) {
        return start(mode, targetRole, null, profile, questions, maxQuestionCount,
                configuration, requestId);
    }

    public InterviewSession start(InterviewSessionMode mode, String targetRole,
                                  String resumeVersionId,
                                  InterviewPreparationProfile profile,
                                  List<InterviewQuestion> questions, int maxQuestionCount,
                                  InterviewConfigurationSnapshot configuration,
                                  String requestId) {
        String normalizedTargetRole = requireText(targetRole, TARGET_ROLE_MAX_LENGTH,
                "目标岗位不能为空", "目标岗位不能超过 100 个字符");
        String normalizedResumeVersionId = resumeVersionId == null || resumeVersionId.isBlank()
                ? null : requireText(resumeVersionId, 36,
                "简历版本 ID 不能为空", "简历版本 ID 不能超过 36 个字符");
        if (mode == null) {
            throw new IllegalArgumentException("面试会话模式不能为空");
        }
        if (profile == null) {
            throw new IllegalArgumentException("面试准备画像不能为空");
        }
        if (questions == null) {
            throw new IllegalArgumentException("面试题不能为空");
        }
        if (configuration == null) {
            throw new IllegalArgumentException("面试配置快照不能为空");
        }
        String normalizedRequestId = requestId == null || requestId.isBlank()
                ? null : requireText(requestId, 100, "创建请求 ID 不能为空", "创建请求 ID 不能超过 100 个字符");
        if (normalizedRequestId != null) {
            Optional<InterviewSession> existing = store.findByRequestId(normalizedRequestId);
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        if (configuration.initialQuestionCount() != questions.size()
                || configuration.maxQuestionCount() != maxQuestionCount) {
            throw new IllegalArgumentException("面试配置题数与确认题单不一致");
        }
        LocalDateTime now = LocalDateTime.now();
        InterviewSession session = new InterviewSession(
                UUID.randomUUID().toString(),
                normalizedTargetRole,
                normalizedResumeVersionId,
                mode,
                profile,
                configuration,
                questions,
                maxQuestionCount,
                List.of(),
                0,
                InterviewSessionStatus.IN_PROGRESS,
                0L,
                null,
                now,
                now
        );
        Optional<InterviewSession> existing = normalizedRequestId == null
                ? Optional.empty() : store.createIfAbsent(session, normalizedRequestId);
        if (existing != null && existing.isPresent()) {
            return existing.get();
        }
        if (normalizedRequestId == null) {
            store.create(session);
        }
        return session;
    }

    public InterviewSession find(String sessionId) {
        String normalizedSessionId = requireText(sessionId, 36,
                "面试会话 ID 不能为空", "面试会话 ID 不能超过 36 个字符");
        return store.findById(normalizedSessionId)
                .orElseThrow(() -> new NoSuchElementException("面试会话不存在"));
    }

    public List<InterviewSessionSummary> findRecent(int limit) {
        if (limit < 1 || limit > 50) {
            throw new IllegalArgumentException("面试历史数量必须在 1 到 50 之间");
        }
        return store.findRecent(limit);
    }

    public InterviewSession submitAnswer(String sessionId, int questionIndex,
                                         long expectedVersion, String answer) {
        return submitAnswer(sessionId, questionIndex, expectedVersion, answer, null);
    }

    public InterviewSession submitAnswer(String sessionId, int questionIndex,
                                         long expectedVersion, String answer,
                                         String conversationContext) {
        String normalizedAnswer = requireText(answer, ANSWER_MAX_LENGTH,
                "回答不能为空", "回答不能超过 10000 个字符");
        String normalizedSessionId = requireText(sessionId, 36,
                "面试会话 ID 不能为空", "面试会话 ID 不能超过 36 个字符");
        if (!submittingSessions.add(normalizedSessionId)) {
            throw new InterviewSessionConflictException("当前会话的回答正在处理中，请等待完成后重试");
        }
        try {
            return evaluateAndSaveAnswer(normalizedSessionId, questionIndex, expectedVersion,
                    normalizedAnswer, conversationContext);
        } finally {
            submittingSessions.remove(normalizedSessionId);
        }
    }

    private InterviewSession evaluateAndSaveAnswer(String sessionId, int questionIndex,
                                                   long expectedVersion, String normalizedAnswer,
                                                   String conversationContext) {
        InterviewSession existing = find(sessionId);
        if (questionIndex != existing.currentQuestionIndex() || expectedVersion != existing.version()) {
            throw new InterviewSessionConflictException("回答请求已过期，请刷新后重试");
        }
        if (existing.status() == InterviewSessionStatus.COMPLETED) {
            throw new InterviewSessionConflictException("面试会话已经完成");
        }
        InterviewQuestion currentQuestion = existing.questions().get(existing.currentQuestionIndex());
        boolean allowFollowUp = existing.questions().size() < existing.maxQuestionCount();
        InterviewAnswerAssessment assessment;
        if (conversationContext == null) {
            assessment = allowFollowUp
                    ? answerEvaluator.evaluate(existing.profile(), currentQuestion, normalizedAnswer,
                    existing.configuration().skill())
                    : answerEvaluator.evaluateWithoutFollowUp(
                    existing.profile(), currentQuestion, normalizedAnswer,
                    existing.configuration().skill());
        } else {
            assessment = allowFollowUp
                    ? answerEvaluator.evaluateWithContext(existing.profile(), currentQuestion,
                    normalizedAnswer, conversationContext, existing.configuration().skill())
                    : answerEvaluator.evaluateWithContextWithoutFollowUp(
                    existing.profile(), currentQuestion, normalizedAnswer, conversationContext,
                    existing.configuration().skill());
        }
        InterviewQuestion followUpQuestion = allowFollowUp
                ? assessment.followUpQuestion() : null;
        InterviewSession updated = existing.answer(
                normalizedAnswer, assessment.evaluation(), followUpQuestion, LocalDateTime.now());
        if (!store.update(updated, expectedVersion)) {
            throw new InterviewSessionConflictException("面试会话已被并发更新，请刷新后重试");
        }
        return updated;
    }

    private String requireText(String value, int maxLength, String requiredMessage, String lengthMessage) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(requiredMessage);
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(lengthMessage);
        }
        return normalized;
    }
}
