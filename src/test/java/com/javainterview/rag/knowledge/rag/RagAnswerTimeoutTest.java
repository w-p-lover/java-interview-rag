package com.javainterview.rag.knowledge.rag;

import com.javainterview.rag.knowledge.vector.MarkdownSearchResult;
import com.javainterview.rag.knowledge.vector.MarkdownSimilaritySearchService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RagAnswerTimeoutTest {
    private final MarkdownSimilaritySearchService search = mock(MarkdownSimilaritySearchService.class);
    private final ChatClient chat = mock(ChatClient.class);
    private final ChatClient.ChatClientRequestSpec request = mock(
            ChatClient.ChatClientRequestSpec.class, RETURNS_DEEP_STUBS);
    private final RagRetrievalLogStore logs = mock(RagRetrievalLogStore.class);
    private final RagAnswerCache cache = mock(RagAnswerCache.class);
    private final MarkdownSearchResult source = new MarkdownSearchResult(
            "HashMap 使用数组。HashMap 不提供并发安全。", "java/map.md", "v1", 0,
            List.of("HashMap"), 0.95);

    private RagAnswerService service(Flux<String> content) {
        when(search.search(anyString(), eq(5), eq(0.60))).thenReturn(List.of(source));
        when(chat.prompt(anyString())).thenReturn(request);
        when(request.options(any(ChatOptions.class))).thenReturn(request);
        when(request.stream().content()).thenReturn(content);
        return new RagAnswerService(search, null, null, chat, logs, Duration.ofMillis(250),
                java.util.concurrent.ForkJoinPool.commonPool(), 1, cache, "index-v1");
    }

    @Test
    void syncConsumesTheModelStreamAndAppliesTheExistingOutputBudget() {
        var result = service(Flux.just("HashMap 使用数组。[资料 1]")).answer("HashMap");

        assertTrue(result.grounded());
        assertEquals("HashMap 使用数组。[资料 1]", result.answer());
        var options = ArgumentCaptor.forClass(ChatOptions.class);
        verify(request).options(options.capture());
        assertEquals(1200, options.getValue().getMaxTokens());
        verify(request, never()).call();
    }

    @Test
    void syncTimeoutPreservesSupportedSentencesAndCancelsTheUpstream() {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var result = service(Flux.concat(Flux.just("HashMap 使用数组。[资料 1]\nHashMap 还"),
                Flux.<String>never()).doOnCancel(() -> cancelled.set(true))).answer("HashMap");

        assertTrue(result.grounded());
        assertTrue(result.answer().startsWith("HashMap 使用数组。[资料 1]"));
        assertTrue(result.answer().contains("生成超时"));
        assertFalse(result.answer().contains("HashMap 还"));
        assertEquals(1, result.claimEvidence().size());
        assertTrue(cancelled.get());
        verify(cache, never()).put(anyString(), any());
        assertTimeoutLog(true);
    }

    @Test
    void streamTimeoutPreservesSupportedSentencesButFiltersConflictsAndUnfinishedText() {
        var events = service(Flux.concat(Flux.just("HashMap 使用数组。[资料 1]\n"
                        + "HashMap 提供并发安全。[资料 1]\nHashMap 还"), Flux.never()))
                .streamAnswer("HashMap").collectList().block(Duration.ofSeconds(3));
        var result = events.get(events.size() - 1);

        assertEquals("sources", events.get(0).type());
        assertTrue(result.grounded());
        assertTrue(result.content().contains("HashMap 使用数组。[资料 1]"));
        assertFalse(result.content().contains("HashMap 提供并发安全"));
        assertFalse(result.content().contains("HashMap 还"));
        assertTrue(result.content().contains("生成超时"));
        verify(cache, never()).put(anyString(), any());
        assertTimeoutLog(true);
    }

    @Test
    void timeoutDoesNotPromoteAnUnfinishedSentenceOrCitationToAnAnswer() {
        var result = service(Flux.concat(Flux.just("HashMap 使用数组。[资"), Flux.never()))
                .answer("HashMap");

        assertFalse(result.grounded());
        assertEquals(List.of(source), result.sources());
        assertTrue(result.claimEvidence().isEmpty());
        assertTimeoutLog(false);
    }

    @Test
    void timeoutWithoutAnyContentStillReturnsSources() {
        var events = service(Flux.never()).streamAnswer("HashMap")
                .collectList().block(Duration.ofSeconds(3));
        var result = events.get(events.size() - 1);

        assertFalse(result.grounded());
        assertEquals(List.of(source), result.sources());
        assertTrue(result.content().contains("生成超时"));
        var options = ArgumentCaptor.forClass(ChatOptions.class);
        verify(request).options(options.capture());
        assertEquals(1200, options.getValue().getMaxTokens());
        assertTimeoutLog(false);
    }

    private void assertTimeoutLog(boolean grounded) {
        var log = ArgumentCaptor.forClass(RagRetrievalLog.class);
        verify(logs).record(log.capture());
        assertEquals(RagRetrievalLogStatus.TIMEOUT, log.getValue().status());
        assertEquals("SERVER_TIMEOUT", log.getValue().errorType());
        assertEquals(grounded, log.getValue().grounded());
    }
}
