package com.javainterview.rag.knowledge.web;

import com.javainterview.rag.knowledge.consistency.KnowledgeIndexConsistencyService;
import com.javainterview.rag.knowledge.document.KnowledgeDocumentMutationConflictException;
import com.javainterview.rag.knowledge.document.MarkdownContentImporter;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class KnowledgeDocumentMutationConflictControllerTest {

    @Test
    void mapsDocumentAndConsistencyRepairConflictsTo409() throws Exception {
        String source = "java/busy.md";
        String message = "该来源的资料正在更新或清理，请等待当前操作结束后重试";
        var importer = mock(MarkdownContentImporter.class);
        var service = mock(KnowledgeIndexConsistencyService.class);
        when(importer.rollbackToVersion(source, "old-version"))
                .thenThrow(new KnowledgeDocumentMutationConflictException(message));
        when(service.repair(source))
                .thenThrow(new KnowledgeDocumentMutationConflictException(message));
        var mvc = MockMvcBuilders.standaloneSetup(
                new MarkdownDocumentController(importer, null, null, null, null),
                new KnowledgeIndexConsistencyController(service)).build();
        mvc.perform(post("/api/knowledge/documents/rollback")
                        .param("source", source).param("version", "old-version"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(message));
        mvc.perform(post("/api/knowledge/documents/consistency/repair").param("source", source))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(message));
    }
}
