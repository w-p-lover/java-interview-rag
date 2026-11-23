package com.javainterview.rag.knowledge.document;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public final class MarkdownContentImporter {

    private final MarkdownImportRegistry registry;
    private final MarkdownHeadingParser headingParser = new MarkdownHeadingParser();
    private final MarkdownSectionChunker sectionChunker = new MarkdownSectionChunker();
    private final KnowledgeDocumentOutlineBuilder outlineBuilder = new KnowledgeDocumentOutlineBuilder();
    private final MarkdownChunkIndexer chunkIndexer;
    private final MarkdownIndexingStateStore indexingStateStore;
    private final int maxChunkTokens;
    // 仅约束当前导入器实例；多实例部署仍需跨实例的来源互斥或代际清理协议。
    private final Set<String> mutatingSources = ConcurrentHashMap.newKeySet();

    public MarkdownContentImporter(MarkdownImportRegistry registry, int maxChunkTokens) {
        this(registry, maxChunkTokens, MarkdownChunkIndexer.noOp());
    }

    public MarkdownContentImporter(MarkdownImportRegistry registry, int maxChunkTokens,
                                   MarkdownChunkIndexer chunkIndexer) {
        this(registry, maxChunkTokens, chunkIndexer, null);
    }

    public MarkdownContentImporter(MarkdownImportRegistry registry, int maxChunkTokens,
                                   MarkdownChunkIndexer chunkIndexer,
                                   MarkdownIndexingStateStore indexingStateStore) {
        this.registry = Objects.requireNonNull(registry, "Markdown 导入登记器不能为空");
        if (maxChunkTokens <= 0) {
            throw new IllegalArgumentException("Chunk 最大 Token 数必须大于 0");
        }
        this.chunkIndexer = Objects.requireNonNull(chunkIndexer, "Markdown Chunk 索引器不能为空");
        this.indexingStateStore = indexingStateStore;
        this.maxChunkTokens = maxChunkTokens;
    }

    public MarkdownImportResult importContent(String source, String content) {
        return importContent(source, content, null);
    }

    public MarkdownImportResult importContent(String source, String content, String attemptId) {
        return importContent(source, content, attemptId, null);
    }

    public MarkdownImportResult importContent(String source, String content,
                                              String attemptId, String fileId) {
        MarkdownDocument document = MarkdownDocument.create(source, content);
        List<MarkdownSection> sections = headingParser.parse(document);
        return importDocument(document, sections, attemptId, fileId);
    }

    public MarkdownImportResult importStructuredContent(String source, String content,
                                                        List<MarkdownSection> sections) {
        return importStructuredContent(source, content, sections, null);
    }

    public MarkdownImportResult importStructuredContent(String source, String content,
                                                        List<MarkdownSection> sections,
                                                        String attemptId) {
        return importStructuredContent(source, content, sections, attemptId, null);
    }

    public MarkdownImportResult importStructuredContent(String source, String content,
                                                        List<MarkdownSection> sections,
                                                        String attemptId, String fileId) {
        MarkdownDocument document = MarkdownDocument.create(source, content);
        return importDocument(document, validateSections(document, sections), attemptId, fileId);
    }

    private MarkdownImportResult importDocument(MarkdownDocument document,
                                                List<MarkdownSection> sections,
                                                String attemptId,
                                                String fileId) {
        return mutateSource(document.source(),
                () -> doImportDocument(document, sections, attemptId, fileId));
    }

    private MarkdownImportResult doImportDocument(MarkdownDocument document,
                                                  List<MarkdownSection> sections,
                                                  String attemptId, String fileId) {
        List<MarkdownChunk> chunks = sectionChunker.chunk(sections, maxChunkTokens);
        KnowledgeDocumentOutline outline = outlineBuilder.build(sections, chunks);
        if (!registry.register(document, outline, sections, fileId)) {
            retryFailedCleanup(document);
            return new MarkdownImportResult(document, false, List.of());
        }
        try {
            if (attemptId == null) {
                chunkIndexer.index(document, chunks);
            } else {
                chunkIndexer.index(document, chunks, attemptId);
            }
        } catch (RuntimeException exception) {
            compensateFailedIndex(document, exception);
            try {
                registry.unregister(document);
            } catch (RuntimeException unregisterException) {
                exception.addSuppressed(unregisterException);
            }
            throw exception;
        }
        chunkIndexer.deleteOtherVersions(document);
        return new MarkdownImportResult(document, true, chunks);
    }

    private void compensateFailedIndex(MarkdownDocument document, RuntimeException failure) {
        if (chunkIndexer.cleansFailedWrites()) {
            return;
        }
        try {
            chunkIndexer.deleteVersion(document);
        } catch (RuntimeException compensationException) {
            failure.addSuppressed(compensationException);
        }
    }

    private void retryFailedCleanup(MarkdownDocument document) {
        if (indexingStateStore == null) {
            return;
        }
        boolean currentVersion = registry.findVersionsBySource(document.source()).stream()
                .findFirst()
                .map(version -> version.version().equals(document.version()))
                .orElse(false);
        boolean cleanupFailed = indexingStateStore.find(document.source(), document.version())
                .map(state -> state.status() == MarkdownIndexingStatus.FAILED)
                .orElse(false);
        if (currentVersion && cleanupFailed) {
            chunkIndexer.deleteOtherVersions(document);
        }
    }

    public MarkdownRebuildResult rebuildContent(String source, String content) {
        return rebuildContent(source, content, null);
    }

    public MarkdownRebuildResult rebuildContent(String source, String content, String attemptId) {
        return rebuildContent(source, content, attemptId, null);
    }

    public MarkdownRebuildResult rebuildContent(String source, String content,
                                                String attemptId, String fileId) {
        MarkdownDocument document = MarkdownDocument.create(source, content);
        return rebuildDocument(document, headingParser.parse(document), attemptId, fileId);
    }

    public MarkdownRebuildResult rebuildStructuredContent(String source, String content,
                                                           List<MarkdownSection> sections) {
        return rebuildStructuredContent(source, content, sections, null);
    }

    public MarkdownRebuildResult rebuildStructuredContent(String source, String content,
                                                           List<MarkdownSection> sections,
                                                           String attemptId) {
        return rebuildStructuredContent(source, content, sections, attemptId, null);
    }

    public MarkdownRebuildResult rebuildStructuredContent(String source, String content,
                                                           List<MarkdownSection> sections,
                                                           String attemptId, String fileId) {
        MarkdownDocument document = MarkdownDocument.create(source, content);
        return rebuildDocument(document, validateSections(document, sections), attemptId, fileId);
    }

    public MarkdownRebuildResult rebuildCurrentSnapshot(String source) {
        Objects.requireNonNull(source, "文档来源不能为空");
        List<KnowledgeDocumentSummary> versions = registry.findVersionsBySource(source);
        if (versions.isEmpty()) {
            throw new IllegalArgumentException("资料不存在");
        }
        KnowledgeDocumentSummary current = versions.get(0);
        KnowledgeDocumentSnapshot snapshot = registry.findSnapshot(source, current.version())
                .orElseThrow(() -> new IllegalArgumentException(
                        "当前版本没有可恢复快照，请重新上传原文件"));
        List<MarkdownSection> sections = snapshot.sections().isEmpty()
                ? headingParser.parse(snapshot.document())
                : validateSections(snapshot.document(), snapshot.sections());
        return rebuildDocument(snapshot.document(), sections, null, null);
    }

    public MarkdownRebuildResult rollbackToVersion(String source, String version) {
        Objects.requireNonNull(source, "文档来源不能为空");
        Objects.requireNonNull(version, "文档版本不能为空");
        return mutateSource(source, () -> doRollbackToVersion(source, version));
    }

    private MarkdownRebuildResult doRollbackToVersion(String source, String version) {
        List<KnowledgeDocumentSummary> versions = registry.findVersionsBySource(source);
        if (versions.isEmpty()) {
            throw new IllegalArgumentException("资料不存在");
        }
        if (versions.get(0).version().equals(version)) {
            throw new IllegalArgumentException("目标版本已经是当前版本");
        }
        KnowledgeDocumentSnapshot snapshot = registry.findSnapshot(source, version)
                .orElseThrow(() -> new IllegalArgumentException("该历史版本没有可恢复快照，请重新上传原文件"));
        KnowledgeDocumentSnapshot currentSnapshot = registry.findSnapshot(source, versions.get(0).version())
                .orElseThrow(() -> new IllegalArgumentException(
                        "当前版本没有可恢复快照，无法在回退失败时恢复索引，请重新上传当前版本原文件"));
        PreparedSnapshot target = prepareSnapshot(snapshot);
        PreparedSnapshot originalCurrent = prepareSnapshot(currentSnapshot);
        try {
            chunkIndexer.rebuild(target.document(), target.chunks());
            registry.updateOutline(target.document(), target.outline());
            if (!registry.activate(source, version)) {
                throw new IllegalStateException("历史版本激活失败");
            }
            boolean activated = registry.findVersionsBySource(source).stream()
                    .findFirst()
                    .map(current -> current.version().equals(version))
                    .orElse(false);
            if (!activated) {
                throw new IllegalStateException("历史版本激活后未成为当前版本");
            }
        } catch (RuntimeException exception) {
            if (indexingStateStore != null) {
                indexingStateStore.markFailed(target.document(), target.chunks().size(), exception);
            }
            restoreCurrentVersion(originalCurrent, exception);
            throw exception;
        }
        return new MarkdownRebuildResult(target.document(), target.chunks());
    }

    private PreparedSnapshot prepareSnapshot(KnowledgeDocumentSnapshot snapshot) {
        MarkdownDocument document = snapshot.document();
        List<MarkdownSection> sections = snapshot.sections().isEmpty()
                ? headingParser.parse(document)
                : validateSections(document, snapshot.sections());
        List<MarkdownChunk> chunks = sectionChunker.chunk(sections, maxChunkTokens);
        return new PreparedSnapshot(document, chunks, outlineBuilder.build(sections, chunks));
    }

    private void restoreCurrentVersion(PreparedSnapshot snapshot,
                                       RuntimeException rollbackFailure) {
        MarkdownDocument document = snapshot.document();
        try {
            chunkIndexer.rebuild(document, snapshot.chunks());
            registry.updateOutline(document, snapshot.outline());
            if (!registry.activate(document.source(), document.version())) {
                throw new IllegalStateException("原当前版本恢复激活失败");
            }
            boolean restored = registry.findVersionsBySource(document.source()).stream()
                    .findFirst()
                    .map(current -> current.version().equals(document.version()))
                    .orElse(false);
            if (!restored) {
                throw new IllegalStateException("原当前版本恢复后未成为当前版本");
            }
        } catch (RuntimeException compensationFailure) {
            if (indexingStateStore != null) {
                indexingStateStore.markFailed(document, snapshot.chunks().size(), compensationFailure);
            }
            if (compensationFailure != rollbackFailure) {
                rollbackFailure.addSuppressed(compensationFailure);
            }
        }
    }

    private record PreparedSnapshot(MarkdownDocument document, List<MarkdownChunk> chunks,
                                    KnowledgeDocumentOutline outline) {
    }

    private MarkdownRebuildResult rebuildDocument(MarkdownDocument document,
                                                   List<MarkdownSection> sections,
                                                   String attemptId,
                                                   String fileId) {
        return mutateSource(document.source(),
                () -> doRebuildDocument(document, sections, attemptId, fileId));
    }

    private MarkdownRebuildResult doRebuildDocument(MarkdownDocument document,
                                                    List<MarkdownSection> sections,
                                                    String attemptId, String fileId) {
        List<KnowledgeDocumentSummary> versions = registry.findVersionsBySource(document.source());
        boolean registered = versions.stream()
                .anyMatch(version -> version.version().equals(document.version()));
        if (!registered) {
            throw new IllegalArgumentException("文档版本尚未导入，不能重建");
        }
        if (!versions.get(0).version().equals(document.version())) {
            throw new IllegalArgumentException("只能重建当前版本，历史版本不能直接恢复为检索版本");
        }
        List<MarkdownChunk> chunks = sectionChunker.chunk(sections, maxChunkTokens);
        try {
            if (attemptId == null) {
                chunkIndexer.rebuild(document, chunks);
            } else {
                chunkIndexer.rebuild(document, chunks, attemptId);
            }
            registry.updateOutline(document, outlineBuilder.build(sections, chunks));
            if (fileId != null) {
                registry.attachFile(document.source(), document.version(), fileId);
            }
        } catch (RuntimeException exception) {
            // 章节目录更新失败时，不能让索引状态继续保持 READY；下次巡检必须暴露这次重建未完整收口。
            if (indexingStateStore != null) {
                indexingStateStore.markFailed(document, chunks.size(), exception);
            }
            throw exception;
        }
        return new MarkdownRebuildResult(document, chunks);
    }

    private List<MarkdownSection> validateSections(MarkdownDocument document,
                                                   List<MarkdownSection> sections) {
        Objects.requireNonNull(sections, "结构化章节不能为空");
        List<MarkdownSection> copy = List.copyOf(sections);
        for (int index = 0; index < copy.size(); index++) {
            MarkdownSection section = Objects.requireNonNull(copy.get(index), "结构化章节不能为空");
            if (!section.source().equals(document.source())) {
                throw new IllegalArgumentException("结构化章节来源必须与文档来源一致");
            }
            if (section.order() != index) {
                throw new IllegalArgumentException("结构化章节顺序必须连续且从 0 开始");
            }
        }
        return copy;
    }

    public boolean deleteBySource(String source) {
        Objects.requireNonNull(source, "文档来源不能为空");
        if (source.isBlank()) {
            throw new IllegalArgumentException("文档来源不能为空");
        }
        if (!source.equals(source.strip())) {
            throw new IllegalArgumentException("文档来源不能包含首尾空白");
        }
        return mutateSource(source, () -> {
            chunkIndexer.deleteBySource(source);
            return registry.unregisterBySource(source);
        });
    }

    private <T> T mutateSource(String source, Supplier<T> operation) {
        // 保护范围包含登记、发布后的清理和失败补偿；不能在发布时提前释放。
        if (!mutatingSources.add(source)) {
            throw new KnowledgeDocumentMutationConflictException(
                    "该来源的资料正在更新或清理，请等待当前操作结束后重试");
        }
        try {
            return operation.get();
        } finally {
            mutatingSources.remove(source);
        }
    }
}
