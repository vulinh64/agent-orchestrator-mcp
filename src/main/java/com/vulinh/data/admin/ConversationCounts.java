package com.vulinh.data.admin;

import lombok.Builder;
import lombok.With;

/** Retained conversation entries, including expired ones awaiting cleanup. */
@Builder
@With
public record ConversationCounts(
    int questions, int pending, int answered, int answers, int highestPerSender) {}
