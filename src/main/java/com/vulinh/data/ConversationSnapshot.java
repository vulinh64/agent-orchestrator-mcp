package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * Excerpt-only view of the caller's conversations. {@code sequence} is the latest change number;
 * pass it as {@code afterSequence} on the next poll to receive only newer questions and answers.
 */
@Builder
@With
public record ConversationSnapshot(
    long sequence, List<QuestionHeader> incoming, List<AnswerHeader> answered) {

  public ConversationSnapshot {
    incoming = incoming == null ? List.of() : List.copyOf(incoming);
    answered = answered == null ? List.of() : List.copyOf(answered);
  }
}
