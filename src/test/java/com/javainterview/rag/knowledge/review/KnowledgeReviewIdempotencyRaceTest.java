package com.javainterview.rag.knowledge.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.javainterview.rag.interview.evaluation.InterviewAnswerAssessment;
import com.javainterview.rag.interview.evaluation.InterviewAnswerEvaluation;
import com.javainterview.rag.interview.evaluation.InterviewAnswerEvaluator;
import com.javainterview.rag.knowledge.persistence.KnowledgeReviewAttemptEntity;
import com.javainterview.rag.knowledge.persistence.KnowledgeReviewAttemptMapper;
import com.javainterview.rag.knowledge.persistence.MySqlKnowledgeReviewAttemptStore;
import com.javainterview.rag.knowledge.rag.RagAnswerClaimEvidenceStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class KnowledgeReviewIdempotencyRaceTest {
    @Test
    void rejectsSameKeyWithDifferentAnswerEvenWhenBothPrechecksWereEmpty() throws Exception {
        verifyRace("task-1", "另一回答", false);
    }

    @Test
    void rejectsSameKeyWithDifferentTaskEvenWhenBothPrechecksWereEmpty() throws Exception {
        verifyRace("task-2", "原回答", false);
    }

    @Test
    void replaysPersistedResultForMatchingConcurrentRequestAndLaterRetry() throws Exception {
        verifyRace("task-1", "原回答", true);
    }

    private void verifyRace(String winnerTaskId, String winnerAnswer, boolean sameRequest) throws Exception {
        var mapper = mock(KnowledgeReviewAttemptMapper.class);
        var saved = new AtomicReference<KnowledgeReviewAttemptEntity>();
        when(mapper.findByIdempotencyKey("shared-key")).thenAnswer(call -> saved.get());
        when(mapper.insertAttempt(any())).thenAnswer(call -> saved.compareAndSet(null, call.getArgument(0)) ? 1 : 0);
        var tasks = mock(KnowledgeReviewTaskStore.class);
        when(tasks.find(null, null, null)).thenReturn(List.of(task("task-1"), task("task-2")));
        var evaluationStarted = new CountDownLatch(1);
        var resumeEvaluation = new CountDownLatch(1);
        var calls = new AtomicInteger();
        InterviewAnswerEvaluator evaluator = (profile, question, answer) -> {
            if (calls.incrementAndGet() == 1) {
                evaluationStarted.countDown();
                try {
                    if (!resumeEvaluation.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待评价恢复超时");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }
            return new InterviewAnswerAssessment(new InterviewAnswerEvaluation(
                    80, 80, 80, 80, List.of(), List.of(), "建议", true), null);
        };
        var json = new ObjectMapper().findAndRegisterModules();
        var service = new KnowledgeReviewTaskService(tasks, new MySqlKnowledgeReviewAttemptStore(mapper, json), evaluator);
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeReviewTaskController(service)).build();
        var executor = Executors.newSingleThreadExecutor();
        var first = executor.submit(() -> mvc.perform(post("/api/knowledge/review-tasks/task-1/attempts")
                .header("Idempotency-Key", "shared-key").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new KnowledgeReviewAttemptRequest(" 原回答 ")))).andReturn());
        try {
            assertTrue(evaluationStarted.await(10, TimeUnit.SECONDS));
            var winner = service.submitAttempt(winnerTaskId, winnerAnswer, "shared-key");
            resumeEvaluation.countDown();
            var response = first.get(10, TimeUnit.SECONDS).getResponse();
            if (sameRequest) {
                assertEquals(200, response.getStatus());
                assertEquals(winner.id(), json.readTree(response.getContentAsString()).get("id").asText());
            } else {
                assertEquals(400, response.getStatus(), response.getContentAsString());
                assertEquals("幂等键已用于其他复习请求",
                        json.readTree(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                                .get("message").asText());
                assertFalse(response.getContentAsString().contains(winner.id()));
                assertThrows(IllegalArgumentException.class,
                        () -> service.submitAttempt("task-1", "原回答", "shared-key"));
            }
            assertEquals(winner, service.submitAttempt(winnerTaskId, winnerAnswer, "shared-key"));
            assertEquals(winner.id(), saved.get().getId());
            assertEquals(winnerTaskId, saved.get().getTaskId());
            assertEquals(winnerAnswer, saved.get().getAnswer());
            assertEquals(2, calls.get(), "已存在的幂等重放不得再次评价");
            verify(mapper, times(2)).insertAttempt(any());
        } finally {
            resumeEvaluation.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private KnowledgeReviewTask task(String id) {
        return new KnowledgeReviewTask(id, "问题", "断言", RagAnswerClaimEvidenceStatus.CITATION_INVALID,
                List.of(), KnowledgeReviewTaskStatus.PENDING, null,
                LocalDateTime.of(2026, 11, 25, 9, 0), null);
    }
}
