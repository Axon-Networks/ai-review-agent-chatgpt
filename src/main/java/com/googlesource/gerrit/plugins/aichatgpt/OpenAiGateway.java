// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import java.time.Duration;
import java.util.List;

interface OpenAiGateway {
  Duration DEFAULT_OPERATION_BUDGET = Duration.ofSeconds(60);

  record Usage(
      boolean known,
      long inputTokens,
      long cachedInputTokens,
      long outputTokens,
      long reasoningTokens,
      long totalTokens) {
    static Usage unknown() {
      return new Usage(false, 0, 0, 0, 0, 0);
    }

    static Usage known(
        long inputTokens,
        long cachedInputTokens,
        long outputTokens,
        long reasoningTokens,
        long totalTokens) {
      return new Usage(
          true, inputTokens, cachedInputTokens, outputTokens, reasoningTokens, totalTokens);
    }

    public Usage {
      if (inputTokens < 0
          || cachedInputTokens < 0
          || outputTokens < 0
          || reasoningTokens < 0
          || totalTokens < 0) {
        throw new IllegalArgumentException("token usage must not be negative");
      }
    }
  }

  record ReviewResponse(String text, Usage usage) {
    public ReviewResponse {
      if (text == null || text.isBlank()) {
        throw new IllegalArgumentException("review text must be present");
      }
      usage = java.util.Objects.requireNonNull(usage, "usage");
    }
  }

  default List<String> listModels(String apiKey) throws OpenAiException {
    return listModels(apiKey, DEFAULT_OPERATION_BUDGET);
  }

  List<String> listModels(String apiKey, Duration operationBudget) throws OpenAiException;

  /** Performs one provider attempt, for calls charged to the shared site credential. */
  List<String> listModelsSingleAttempt(String apiKey, Duration operationBudget)
      throws OpenAiException;

  default String review(String apiKey, String model, String prompt) throws OpenAiException {
    return review(apiKey, model, prompt, DEFAULT_OPERATION_BUDGET);
  }

  String review(String apiKey, String model, String prompt, Duration operationBudget)
      throws OpenAiException;

  default ReviewResponse reviewWithUsage(
      String apiKey, String model, String prompt, String safetyIdentifier, Duration operationBudget)
      throws OpenAiException {
    return new ReviewResponse(review(apiKey, model, prompt, operationBudget), Usage.unknown());
  }

  /** Performs one provider attempt, for calls charged to the shared site credential. */
  ReviewResponse reviewWithUsageSingleAttempt(
      String apiKey, String model, String prompt, String safetyIdentifier, Duration operationBudget)
      throws OpenAiException;
}
