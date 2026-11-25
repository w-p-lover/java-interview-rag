package com.javainterview.rag.knowledge.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.javainterview.rag.interview.evaluation.InterviewAnswerEvaluation;
import com.javainterview.rag.knowledge.review.KnowledgeReviewAttempt;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MySqlKnowledgeReviewAttemptStoreTest {
    private final KnowledgeReviewAttemptMapper mapper = mock(KnowledgeReviewAttemptMapper.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final MySqlKnowledgeReviewAttemptStore store = new MySqlKnowledgeReviewAttemptStore(mapper, json);

    @Test
    void returnsPersistedWinnerOnlyForTheSameTaskAndAnswer() throws Exception {
        var saved = attempt("saved", "task-1", "同一回答");
        when(mapper.findByIdempotencyKey("retry-key")).thenReturn(entity(saved));
        var result = store.create("retry-key", attempt("candidate", "task-1", "同一回答"));
        assertEquals(saved, result);
        verify(mapper).insertAttempt(any());
    }

    @Test
    void rejectsDifferentTaskOrAnswerAfterInsertIsIgnored() throws Exception {
        when(mapper.findByIdempotencyKey("retry-key"))
                .thenReturn(entity(attempt("saved", "task-1", "原回答")));
        assertEquals("幂等键已用于其他复习请求", assertThrows(IllegalArgumentException.class,
                () -> store.create("retry-key", attempt("candidate", "task-2", "原回答"))).getMessage());
        assertEquals("幂等键已用于其他复习请求", assertThrows(IllegalArgumentException.class,
                () -> store.create("retry-key", attempt("candidate", "task-1", "另一回答"))).getMessage());
    }

    @Test
    void failsWhenNoPersistedResultCanBeReadInsteadOfReturningUnsavedCandidate() {
        for (int affected : List.of(0, 1)) {
            when(mapper.insertAttempt(any())).thenReturn(affected);
            assertThrows(IllegalStateException.class,
                    () -> store.create("retry-key", attempt("candidate", "task-1", "回答")));
        }
    }

    @Test
    void retainsPersistenceFailureCause() {
        var failure = new IllegalStateException("存储不可用");
        doThrow(failure).when(mapper).insertAttempt(any());
        var error = assertThrows(IllegalStateException.class,
                () -> store.create("retry-key", attempt("candidate", "task-1", "回答")));
        assertEquals("知识复习回答保存失败", error.getMessage());
        assertSame(failure, error.getCause());
        verify(mapper, never()).findByIdempotencyKey(any());
    }

    private KnowledgeReviewAttempt attempt(String id, String taskId, String answer) {
        return new KnowledgeReviewAttempt(id, taskId, answer,
                new InterviewAnswerEvaluation(80, 80, 80, 80, List.of(), List.of(), "建议", true),
                LocalDateTime.of(2026, 11, 25, 9, 0));
    }

    private KnowledgeReviewAttemptEntity entity(KnowledgeReviewAttempt attempt) throws Exception {
        var entity = new KnowledgeReviewAttemptEntity();
        entity.setId(attempt.id());
        entity.setTaskId(attempt.taskId());
        entity.setIdempotencyKey("retry-key");
        entity.setAnswer(attempt.answer());
        entity.setEvaluationJson(json.writeValueAsString(attempt.evaluation()));
        entity.setCreatedAt(attempt.createdAt());
        return entity;
    }
}
