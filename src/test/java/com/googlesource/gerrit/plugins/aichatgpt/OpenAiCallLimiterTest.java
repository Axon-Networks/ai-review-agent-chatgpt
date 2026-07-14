// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gerrit.entities.Account;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class OpenAiCallLimiterTest {
  private static final Account.Id ACCOUNT_ONE = Account.id(1000001);
  private static final Account.Id ACCOUNT_TWO = Account.id(1000002);
  private static final Account.Id ACCOUNT_THREE = Account.id(1000003);
  private static final Duration INITIAL_COOLDOWN = Duration.ofSeconds(2);
  private static final Duration MAX_COOLDOWN = Duration.ofSeconds(4);
  private static final Duration STATE_RETENTION = Duration.ofMinutes(1);

  @Test
  void rejectsAConcurrentCallForTheSameAccountWithoutWaiting() throws Exception {
    OpenAiCallLimiter limiter = new OpenAiCallLimiter(8);

    String result =
        limiter.execute(
            ACCOUNT_ONE,
            () -> {
              assertThrows(
                  OpenAiBusyException.class,
                  () -> limiter.execute(ACCOUNT_ONE, () -> "unexpected"));
              return "first call";
            });

    assertEquals("first call", result);
  }

  @Test
  void rejectsCallsBeyondTheGlobalLimitWithoutWaiting() throws Exception {
    OpenAiCallLimiter limiter = new OpenAiCallLimiter(1);

    limiter.execute(
        ACCOUNT_ONE,
        () -> {
          assertThrows(
              OpenAiBusyException.class,
              () -> limiter.execute(ACCOUNT_TWO, () -> "unexpected"));
          return "first call";
        });
  }

  @Test
  void appliesCooldownAfterAnUpstreamFailureWithoutBlockingOtherAccounts() throws Exception {
    MutableClock clock = new MutableClock();
    OpenAiCallLimiter limiter = newLimiter(1, clock, 10);

    failUpstream(limiter, ACCOUNT_ONE);

    assertThrows(
        OpenAiBusyException.class, () -> limiter.execute(ACCOUNT_ONE, () -> "too early"));
    assertEquals("other account", limiter.execute(ACCOUNT_TWO, () -> "other account"));

    clock.advance(INITIAL_COOLDOWN);
    assertEquals("recovered", limiter.execute(ACCOUNT_ONE, () -> "recovered"));
  }

  @Test
  void doublesFailureCooldownUpToTheConfiguredBoundAndSuccessResetsIt() throws Exception {
    MutableClock clock = new MutableClock();
    OpenAiCallLimiter limiter = newLimiter(1, clock, 10);

    failUpstream(limiter, ACCOUNT_ONE);
    clock.advance(INITIAL_COOLDOWN);
    failUpstream(limiter, ACCOUNT_ONE);

    clock.advance(MAX_COOLDOWN.minusSeconds(1));
    assertThrows(
        OpenAiBusyException.class, () -> limiter.execute(ACCOUNT_ONE, () -> "too early"));
    clock.advance(Duration.ofSeconds(1));
    failUpstream(limiter, ACCOUNT_ONE);

    clock.advance(MAX_COOLDOWN);
    assertEquals("success", limiter.execute(ACCOUNT_ONE, () -> "success"));

    failUpstream(limiter, ACCOUNT_ONE);
    clock.advance(INITIAL_COOLDOWN);
    assertEquals("reset", limiter.execute(ACCOUNT_ONE, () -> "reset"));
  }

  @Test
  void expiresOldFailureHistory() throws Exception {
    MutableClock clock = new MutableClock();
    OpenAiCallLimiter limiter =
        new OpenAiCallLimiter(
            1,
            clock,
            INITIAL_COOLDOWN,
            MAX_COOLDOWN,
            Duration.ofSeconds(10),
            10);

    failUpstream(limiter, ACCOUNT_ONE);
    clock.advance(INITIAL_COOLDOWN);
    failUpstream(limiter, ACCOUNT_ONE);

    clock.advance(Duration.ofSeconds(10));
    failUpstream(limiter, ACCOUNT_ONE);
    clock.advance(INITIAL_COOLDOWN);

    assertEquals("expired", limiter.execute(ACCOUNT_ONE, () -> "expired"));
  }

  @Test
  void evictsOldestFailureHistoryWhenTheAccountBoundIsReached() throws Exception {
    MutableClock clock = new MutableClock();
    OpenAiCallLimiter limiter = newLimiter(1, clock, 2);

    failUpstream(limiter, ACCOUNT_ONE);
    failUpstream(limiter, ACCOUNT_TWO);
    failUpstream(limiter, ACCOUNT_THREE);

    clock.advance(INITIAL_COOLDOWN);
    failUpstream(limiter, ACCOUNT_ONE);
    clock.advance(INITIAL_COOLDOWN);

    assertEquals("evicted", limiter.execute(ACCOUNT_ONE, () -> "evicted"));
  }

  private static OpenAiCallLimiter newLimiter(
      int maxConcurrentCalls, MutableClock clock, int maxTrackedAccounts) {
    return new OpenAiCallLimiter(
        maxConcurrentCalls,
        clock,
        INITIAL_COOLDOWN,
        MAX_COOLDOWN,
        STATE_RETENTION,
        maxTrackedAccounts);
  }

  private static void failUpstream(OpenAiCallLimiter limiter, Account.Id accountId) {
    assertThrows(
        OpenAiException.class,
        () ->
            limiter.execute(
                accountId,
                () -> {
                  throw new OpenAiException(502, "fixed safe message");
                }));
  }

  private static final class MutableClock extends Clock {
    private Instant instant = Instant.parse("2026-07-14T00:00:00Z");

    private void advance(Duration duration) {
      instant = instant.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      if (!ZoneOffset.UTC.equals(zone)) {
        throw new IllegalArgumentException("Only UTC is supported by this test clock");
      }
      return this;
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }
}
