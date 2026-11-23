package com.javainterview.rag.knowledge.document;

import com.javainterview.rag.knowledge.vector.LuceneMarkdownChunkIndex;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MarkdownContentImporterConcurrencyTest {

    @Test
    void rejectsSameSourceMutationsUntilPublishedGenerationCleanupFinishes() throws Exception {
        var store = new InMemoryMarkdownIndexingStateStore();
        var cleanupEntered = new CountDownLatch(1);
        var resumeCleanup = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        String source = "java/cleanup-race.md";
        String content = "# Java\npublishedMarker";
        try (var index = new LuceneMarkdownChunkIndex(new ByteBuffersDirectory(),
                KnowledgeIndexVersionMetadata.current(), store)) {
            var delegate = mock(GenerationAwareMarkdownChunkIndexer.class,
                    org.mockito.AdditionalAnswers.delegatesTo(index));
            var importer = new MarkdownContentImporter(new InMemoryMarkdownImportRegistry(),
                    100, new TrackingMarkdownChunkIndexer(delegate, store), store);
            var imported = importer.importContent(source, content);
            doAnswer(call -> {
                MarkdownDocument document = call.getArgument(0);
                MarkdownIndexBuild build = call.getArgument(1);
                if ("attempt-A".equals(build.attemptId())) {
                    cleanupEntered.countDown();
                    assertTrue(resumeCleanup.await(10, TimeUnit.SECONDS));
                }
                index.deleteOtherGenerations(document, build);
                return null;
            }).when(delegate).deleteOtherGenerations(any(), any());
            var older = executor.submit(() -> importer.rebuildContent(source, content, "attempt-A"));
            try {
                assertTrue(cleanupEntered.await(10, TimeUnit.SECONDS));
                String published = store.find(source, imported.document().version())
                        .orElseThrow().publishedGeneration();
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.rebuildContent(source, content, "attempt-B"));
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.importContent(source, "# Java\nchangedMarker"));
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.importStructuredContent(source, content, List.of()));
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.rebuildStructuredContent(source, content, List.of()));
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.rebuildCurrentSnapshot(source));
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.rollbackToVersion(source, "unused-version"));
                assertThrows(KnowledgeDocumentMutationConflictException.class,
                        () -> importer.deleteBySource(source));
                assertTrue(importer.importContent("java/other.md", "# Java\notherMarker").imported());
                assertEquals(published, store.find(source, imported.document().version())
                        .orElseThrow().publishedGeneration());
                resumeCleanup.countDown();
                older.get(10, TimeUnit.SECONDS);
                assertEquals(1, index.countBySource(source));
                assertEquals(1, index.search("publishedMarker", 5).size());
                importer.rebuildContent(source, content, "attempt-B");
                assertEquals(1, index.countBySource(source));
                assertEquals(1, index.search("publishedMarker", 5).size());
            } finally {
                resumeCleanup.countDown();
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void keepsGuardDuringVersionCleanupAndReleasesItAfterFailure() throws Exception {
        var registry = new InMemoryMarkdownImportRegistry();
        var store = new InMemoryMarkdownIndexingStateStore();
        var delegate = mock(MarkdownChunkIndexer.class);
        var importer = new MarkdownContentImporter(registry, 100,
                new TrackingMarkdownChunkIndexer(delegate, store), store);
        String source = "java/version-cleanup.md";
        String content = "# Java\noriginalMarker";
        var cleanupEntered = new CountDownLatch(1);
        var resumeCleanup = new CountDownLatch(1);
        doAnswer(call -> {
            cleanupEntered.countDown();
            assertTrue(resumeCleanup.await(10, TimeUnit.SECONDS));
            throw new IllegalStateException("清理失败");
        }).doNothing().when(delegate).deleteOtherVersions(any());
        var executor = Executors.newSingleThreadExecutor();
        var first = executor.submit(() -> importer.importContent(source, content));
        try {
            assertTrue(cleanupEntered.await(10, TimeUnit.SECONDS));
            assertThrows(KnowledgeDocumentMutationConflictException.class,
                    () -> importer.importContent(source, "# Java\nnewMarker"));
            resumeCleanup.countDown();
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> first.get(10, TimeUnit.SECONDS));
            assertEquals("清理失败", failure.getCause().getMessage());
            assertFalse(importer.importContent(source, content).imported());
            assertEquals(MarkdownIndexingStatus.READY,
                    store.find(source, MarkdownDocument.create(source, content).version())
                            .orElseThrow().status());
            assertTrue(importer.importContent(source, "# Java\nnewMarker").imported());
            doThrow(new IllegalStateException("删除失败")).doNothing()
                    .when(delegate).deleteBySource(source);
            assertThrows(IllegalStateException.class, () -> importer.deleteBySource(source));
            assertTrue(importer.deleteBySource(source));
            assertTrue(importer.importContent(source, content).imported());
        } finally {
            resumeCleanup.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
