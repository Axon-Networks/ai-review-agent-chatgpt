// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import java.time.Duration;
import java.util.function.LongSupplier;

/** Monotonic, operation-wide budget shared by context construction and OpenAI calls. */
final class ReviewDeadline {
  private static final String TIMEOUT_MESSAGE = "AI review operation timed out";
  private static final Duration UNBOUNDED_TEST_BUDGET = Duration.ofDays(36_500);

  private final Duration budget;
  private final LongSupplier nanoTime;
  private final long startedAt;

  static ReviewDeadline start(Duration budget) {
    return start(budget, System::nanoTime);
  }

  static ReviewDeadline start(Duration budget, LongSupplier nanoTime) {
    return new ReviewDeadline(budget, nanoTime);
  }

  static ReviewDeadline unboundedForCompatibility() {
    return start(UNBOUNDED_TEST_BUDGET);
  }

  private ReviewDeadline(Duration budget, LongSupplier nanoTime) {
    if (budget == null || budget.isZero() || budget.isNegative()) {
      throw new IllegalArgumentException("deadline budget must be positive");
    }
    if (nanoTime == null) {
      throw new IllegalArgumentException("nanoTime must be provided");
    }
    this.budget = budget;
    this.nanoTime = nanoTime;
    this.startedAt = nanoTime.getAsLong();
  }

  Duration remainingOrThrow() throws OpenAiException {
    long elapsed = nanoTime.getAsLong() - startedAt;
    if (elapsed <= 0) {
      return budget;
    }
    long budgetNanos = budget.toNanos();
    if (elapsed >= budgetNanos) {
      throw new OpenAiException(504, TIMEOUT_MESSAGE, OpenAiException.FailureKind.LOCAL, null);
    }
    return Duration.ofNanos(budgetNanos - elapsed);
  }
}
