package com.javainterview.rag.knowledge.rag;

import com.javainterview.rag.knowledge.document.KnowledgeIndexVersionMetadata;
import com.javainterview.rag.knowledge.vector.MarkdownSearchResult;
import com.javainterview.rag.knowledge.vector.MarkdownSimilaritySearchService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RagAnswerSingleFlightTest {
    private static final String QUESTION = "HashMap";
    private static final String ANSWER = "HashMap 使用数组。[资料 1]";
    private final MarkdownSimilaritySearchService search = mock(MarkdownSimilaritySearchService.class);
    private final ChatClient chat = mock(ChatClient.class, RETURNS_DEEP_STUBS);
    private final RagRetrievalLogStore logs = mock(RagRetrievalLogStore.class);
    private final RagAnswerCache cache = mock(RagAnswerCache.class);
    private final AtomicReference<String> version = new AtomicReference<>("knowledge-1");
    private final MarkdownSearchResult source = new MarkdownSearchResult(
            "HashMap 使用数组。", "java/map.md", "v1", 0, List.of("HashMap"), 0.95);

    private RagAnswerService service() {
        return service(Duration.ofSeconds(5));
    }

    private RagAnswerService service(Duration timeout) {
        when(search.search(anyString(), eq(5), eq(0.60))).thenReturn(List.of(source));
        when(cache.get(anyString())).thenReturn(Optional.empty());
        return new RagAnswerService(search, null, null, chat, logs, timeout, Runnable::run,
                4, cache, KnowledgeIndexVersionMetadata.current().toString(), version::get);
    }

    @Test
    void syncOwnerAndStreamWaitersSearchAndGenerateOnceEvenWithoutRedisValue() throws Exception {
        var service = service();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(search.search(QUESTION, 5, 0.60)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(resume.await(5, TimeUnit.SECONDS));
            return List.of(source);
        });
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
        clearInvocations(chat);
        var executor = Executors.newSingleThreadExecutor();
        var owner = executor.submit(() -> service.answer(QUESTION));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var first = service.streamAnswer(QUESTION).collectList().toFuture();
            var second = service.streamAnswer(QUESTION).collectList().toFuture();
            assertFalse(first.isDone());
            assertFalse(second.isDone());
            verify(search).search(QUESTION, 5, 0.60);
            resume.countDown();
            var result = owner.get(5, TimeUnit.SECONDS);
            assertTrue(result.grounded());
            assertEquals(List.of(RagAnswerStreamEvent.complete(result)), first.get(5, TimeUnit.SECONDS));
            assertEquals(List.of(RagAnswerStreamEvent.complete(result)), second.get(5, TimeUnit.SECONDS));
            verify(chat).prompt(anyString());
            verify(cache).get(anyString());
            verify(cache).put(anyString(), eq(result));
            verify(logs).record(any());
        } finally {
            resume.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void streamOwnerServesSyncWaiterWithoutCallingSyncModel() throws Exception {
        var service = service();
        Sinks.Many<String> tokens = Sinks.many().unicast().onBackpressureBuffer();
        when(chat.prompt(anyString()).stream().content()).thenReturn(tokens.asFlux());
        clearInvocations(chat);
        var owner = service.streamAnswer(QUESTION).collectList().toFuture();
        var result = new AtomicReference<RagAnswerResult>();
        var failure = new AtomicReference<Throwable>();
        Thread waiter = new Thread(() -> {
            try { result.set(service.answer(QUESTION)); }
            catch (Throwable error) { failure.set(error); }
        });
        waiter.start();
        try {
            awaitWaiting(waiter);
            assertEquals(Sinks.EmitResult.OK, tokens.tryEmitNext(ANSWER));
            assertEquals(Sinks.EmitResult.OK, tokens.tryEmitComplete());
            waiter.join(5_000);
            assertFalse(waiter.isAlive());
            assertNull(failure.get());
            assertTrue(result.get().grounded());
            var events = owner.get(5, TimeUnit.SECONDS);
            assertEquals("sources", events.get(0).type());
            assertEquals(RagAnswerStreamEvent.complete(result.get()), last(events));
            verify(search).search(QUESTION, 5, 0.60);
            verify(chat).prompt(anyString());
        } finally {
            waiter.interrupt();
            waiter.join(5_000);
            tokens.tryEmitComplete();
        }
    }

    @Test
    void cancellingOneWaiterDoesNotCancelOwnerOrOtherWaiters() throws Exception {
        var service = service();
        Sinks.Many<String> tokens = Sinks.many().unicast().onBackpressureBuffer();
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        when(chat.prompt(anyString()).stream().content())
                .thenReturn(tokens.asFlux().doOnCancel(() -> cancelled.set(true)));
        var owner = service.streamAnswer(QUESTION).collectList().toFuture();
        var detached = service.streamAnswer(QUESTION).subscribe();
        var remaining = service.streamAnswer(QUESTION).collectList().toFuture();
        detached.dispose();
        assertFalse(cancelled.get());
        assertEquals(Sinks.EmitResult.OK, tokens.tryEmitNext(ANSWER));
        assertEquals(Sinks.EmitResult.OK, tokens.tryEmitComplete());
        assertEquals(1, remaining.get(5, TimeUnit.SECONDS).size());
        assertTrue(last(owner.get(5, TimeUnit.SECONDS)).grounded());
        verify(search).search(QUESTION, 5, 0.60);
    }

    @Test
    void ownerCancellationFailsWaitersAndAllowsNewGeneration() throws Exception {
        var service = service();
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.never());
        var owner = service.streamAnswer(QUESTION).subscribe();
        var waiter = service.streamAnswer(QUESTION).collectList().toFuture();
        owner.dispose();
        var error = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> waiter.get(5, TimeUnit.SECONDS));
        assertEquals("共享回答未完成或已取消，请重试", error.getCause().getMessage());
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
        assertTrue(last(service.streamAnswer(QUESTION).collectList().block(Duration.ofSeconds(5))).grounded());
        verify(search, times(2)).search(QUESTION, 5, 0.60);
    }

    @Test
    void streamErrorIsSharedAndDoesNotPoisonLaterRequests() throws Exception {
        var service = service();
        Sinks.Many<String> tokens = Sinks.many().unicast().onBackpressureBuffer();
        when(chat.prompt(anyString()).stream().content()).thenReturn(tokens.asFlux());
        var owner = service.streamAnswer(QUESTION).collectList().toFuture();
        var waiter = service.streamAnswer(QUESTION).collectList().toFuture();
        var failure = new IllegalStateException("模型不可用");
        assertEquals(Sinks.EmitResult.OK, tokens.tryEmitError(failure));
        assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
                () -> owner.get(5, TimeUnit.SECONDS)).getCause());
        assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
                () -> waiter.get(5, TimeUnit.SECONDS)).getCause());
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
        assertTrue(last(service.streamAnswer(QUESTION).collectList().block(Duration.ofSeconds(5))).grounded());
        verify(search, times(2)).search(QUESTION, 5, 0.60);
    }

    @Test
    void differentQuestionHistoryAndKnowledgeVersionDoNotJoinExistingFlight() {
        var service = service();
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.never());
        var owner = service.streamAnswer(QUESTION).subscribe();
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
        try {
            assertTrue(last(service.streamAnswer("解释HashMap").collectList().block()).grounded());
            assertTrue(last(service.streamAnswer(QUESTION, List.of(new RagConversationTurn("旧问题", "旧回答")))
                    .collectList().block()).grounded());
            version.set("knowledge-2");
            assertTrue(last(service.streamAnswer(QUESTION).collectList().block()).grounded());
            verify(search, times(4)).search(anyString(), eq(5), eq(0.60));
        } finally {
            owner.dispose();
        }
    }

    @Test
    void cachedResultStillSkipsRetrievalAndGeneration() {
        var service = service();
        var cached = new RagAnswerResult(ANSWER, true, List.of(source));
        when(cache.get(anyString())).thenReturn(Optional.of(cached));
        assertEquals(cached, service.answer(QUESTION));
        assertEquals(List.of(RagAnswerStreamEvent.complete(cached)), service.streamAnswer(QUESTION).collectList().block());
        verifyNoInteractions(search, chat);
    }

    @Test
    void syncFailureIsSharedAndRegistrationIsReleased() throws Exception {
        var service = service();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var failure = new IllegalStateException("检索失败");
        when(search.search(QUESTION, 5, 0.60)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(resume.await(5, TimeUnit.SECONDS));
            throw failure;
        });
        var executor = Executors.newSingleThreadExecutor();
        var owner = executor.submit(() -> service.answer(QUESTION));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var waiter = service.streamAnswer(QUESTION).collectList().toFuture();
            resume.countDown();
            assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> owner.get(5, TimeUnit.SECONDS)).getCause());
            assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> waiter.get(5, TimeUnit.SECONDS)).getCause());
            doReturn(List.of(source)).when(search).search(QUESTION, 5, 0.60);
            when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
            assertTrue(service.answer(QUESTION).grounded());
            verify(search, times(2)).search(QUESTION, 5, 0.60);
        } finally {
            resume.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void timedOutWaitersDoNotRemoveOrCancelOwner() throws Exception {
        var service = service(Duration.ofMillis(50));
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(search.search(QUESTION, 5, 0.60)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(resume.await(5, TimeUnit.SECONDS));
            return List.of(source);
        });
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
        var executor = Executors.newSingleThreadExecutor();
        var owner = executor.submit(() -> service.answer(QUESTION));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var timedOut = service.streamAnswer(QUESTION).collectList().block(Duration.ofSeconds(5));
            assertFalse(last(timedOut).grounded());
            assertEquals("等待相同问题的回答超时，请稍后重试。", last(timedOut).content());
            assertEquals("等待相同问题的回答超时，请稍后重试。", service.answer(QUESTION).answer());
            assertFalse(owner.isDone());
            verify(search).search(QUESTION, 5, 0.60);
            resume.countDown();
            assertTrue(owner.get(5, TimeUnit.SECONDS).grounded());
        } finally {
            resume.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void redisReadAndWriteFailureDoNotPoisonLaterRequests() {
        var service = service();
        when(cache.get(anyString())).thenThrow(new IllegalStateException("Redis不可用"));
        doThrow(new IllegalStateException("Redis不可用")).when(cache).put(anyString(), any());
        when(chat.prompt(anyString()).stream().content()).thenReturn(Flux.just(ANSWER));
        assertTrue(service.answer(QUESTION).grounded());
        assertTrue(service.answer(QUESTION).grounded());
        verify(search, times(2)).search(QUESTION, 5, 0.60);
    }

    private RagAnswerStreamEvent last(List<RagAnswerStreamEvent> events) {
        return events.get(events.size() - 1);
    }

    private void awaitWaiting(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.isAlive() && System.nanoTime() < deadline) {
            if (thread.getState() == Thread.State.TIMED_WAITING) return;
            Thread.yield();
        }
        fail("同步等待者未进入共享结果等待");
    }
}
