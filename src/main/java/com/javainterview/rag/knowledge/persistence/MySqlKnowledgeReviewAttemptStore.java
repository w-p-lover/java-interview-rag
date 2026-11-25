package com.javainterview.rag.knowledge.persistence;
import com.fasterxml.jackson.databind.ObjectMapper; import com.javainterview.rag.knowledge.review.*; import com.javainterview.rag.interview.evaluation.InterviewAnswerEvaluation; import java.util.*;
public class MySqlKnowledgeReviewAttemptStore implements KnowledgeReviewAttemptStore {
 private final KnowledgeReviewAttemptMapper mapper; private final ObjectMapper objectMapper;
 public MySqlKnowledgeReviewAttemptStore(KnowledgeReviewAttemptMapper mapper,ObjectMapper objectMapper){this.mapper=mapper;this.objectMapper=objectMapper;}
 public KnowledgeReviewAttempt create(KnowledgeReviewAttempt attempt){return create(attempt.id(), attempt);}
 public KnowledgeReviewAttempt create(String idempotencyKey, KnowledgeReviewAttempt attempt) {
  KnowledgeReviewAttemptEntity saved;
  try {
   KnowledgeReviewAttemptEntity e = new KnowledgeReviewAttemptEntity();
   e.setId(attempt.id());e.setTaskId(attempt.taskId());e.setIdempotencyKey(idempotencyKey);
   e.setAnswer(attempt.answer());e.setEvaluationJson(objectMapper.writeValueAsString(attempt.evaluation()));
   e.setCreatedAt(attempt.createdAt());
   mapper.insertAttempt(e);
   saved = mapper.findByIdempotencyKey(idempotencyKey);
  } catch (Exception ex) {
   throw new IllegalStateException("知识复习回答保存失败", ex);
  }
  if (saved == null) {
   throw new IllegalStateException("知识复习回答保存后无法读取，请查询历史后重试");
  }
  // 评价前的幂等检查可能被并发请求穿过，必须核对最终保存结果的归属。
  if (!attempt.taskId().equals(saved.getTaskId()) || !attempt.answer().equals(saved.getAnswer())) {
   throw new IllegalArgumentException("幂等键已用于其他复习请求");
  }
  return toAttempt(saved);
 }
 public Optional<KnowledgeReviewAttempt> findByIdempotencyKey(String idempotencyKey){return Optional.ofNullable(mapper.findByIdempotencyKey(idempotencyKey)).map(this::toAttempt);}
 public List<KnowledgeReviewAttempt> findByTaskId(String taskId){return mapper.findByTaskId(taskId).stream().map(this::toAttempt).toList();}
 private KnowledgeReviewAttempt toAttempt(KnowledgeReviewAttemptEntity e){try{return new KnowledgeReviewAttempt(e.getId(),e.getTaskId(),e.getAnswer(),objectMapper.readValue(e.getEvaluationJson(),InterviewAnswerEvaluation.class),e.getCreatedAt());}catch(Exception ex){throw new IllegalStateException("知识复习回答数据损坏",ex);}}
}
