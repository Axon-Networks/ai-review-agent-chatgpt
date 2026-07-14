// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ReviewDeadlineTest {
  @Test
  void reportsOnlyTheRemainingOperationBudget() throws Exception {
    AtomicLong now = new AtomicLong();
    ReviewDeadline deadline =
        ReviewDeadline.start(Duration.ofSeconds(10), now::get);

    now.set(Duration.ofSeconds(4).toNanos());

    assertEquals(Duration.ofSeconds(6), deadline.remainingOrThrow());
  }

  @Test
  void rejectsWorkAtOrBeyondTheDeadline() {
    AtomicLong now = new AtomicLong();
    ReviewDeadline deadline =
        ReviewDeadline.start(Duration.ofSeconds(10), now::get);
    now.set(Duration.ofSeconds(10).toNanos());

    OpenAiException error =
        assertThrows(OpenAiException.class, deadline::remainingOrThrow);

    assertEquals(504, error.statusCode());
    assertEquals("AI review operation timed out", error.getMessage());
  }
}
