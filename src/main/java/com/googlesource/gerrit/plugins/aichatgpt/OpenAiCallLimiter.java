// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Applies immediate concurrency bounds and account-local cooldowns to slow upstream calls. */
@Singleton
class OpenAiCallLimiter {
  static final int DEFAULT_MAX_CONCURRENT_CALLS = 8;
  static final Duration DEFAULT_INITIAL_FAILURE_COOLDOWN = Duration.ofSeconds(1);
  static final Duration DEFAULT_MAX_FAILURE_COOLDOWN = Duration.ofSeconds(30);
  static final Duration DEFAULT_FAILURE_STATE_RETENTION = Duration.ofMinutes(10);
  static final int DEFAULT_MAX_TRACKED_FAILURE_ACCOUNTS = 10_000;

  @FunctionalInterface
  interface Operation<T> {
    T run() throws OpenAiException, OpenAiBusyException;
  }

  private record FailureState(int consecutiveFailures, Instant retryAt, Instant expiresAt) {
    private boolean isCoolingDownAt(Instant now) {
      return now.isBefore(retryAt);
    }

    private boolean isExpiredAt(Instant now) {
      return !now.isBefore(expiresAt);
    }
  }

  private final ReentrantLock lock = new ReentrantLock(true);
  private final Set<Account.Id> activeAccounts = new HashSet<>();
  private final Map<Account.Id, FailureState> failureStates = new LinkedHashMap<>();
  private final Semaphore globalPermits;
  private final Clock clock;
  private final Duration initialFailureCooldown;
  private final Duration maxFailureCooldown;
  private final Duration failureStateRetention;
  private final int maxTrackedFailureAccounts;

  @Inject
  OpenAiCallLimiter() {
    this(
        DEFAULT_MAX_CONCURRENT_CALLS,
        Clock.systemUTC(),
        DEFAULT_INITIAL_FAILURE_COOLDOWN,
        DEFAULT_MAX_FAILURE_COOLDOWN,
        DEFAULT_FAILURE_STATE_RETENTION,
        DEFAULT_MAX_TRACKED_FAILURE_ACCOUNTS);
  }

  OpenAiCallLimiter(int maxConcurrentCalls) {
    this(
        maxConcurrentCalls,
        Clock.systemUTC(),
        DEFAULT_INITIAL_FAILURE_COOLDOWN,
        DEFAULT_MAX_FAILURE_COOLDOWN,
        DEFAULT_FAILURE_STATE_RETENTION,
        DEFAULT_MAX_TRACKED_FAILURE_ACCOUNTS);
  }

  OpenAiCallLimiter(
      int maxConcurrentCalls,
      Clock clock,
      Duration initialFailureCooldown,
      Duration maxFailureCooldown,
      Duration failureStateRetention,
      int maxTrackedFailureAccounts) {
    if (maxConcurrentCalls < 1) {
      throw new IllegalArgumentException("maxConcurrentCalls must be positive");
    }
    this.clock = Objects.requireNonNull(clock, "clock");
    this.initialFailureCooldown = requirePositive(initialFailureCooldown, "initialFailureCooldown");
    this.maxFailureCooldown = requirePositive(maxFailureCooldown, "maxFailureCooldown");
    this.failureStateRetention = requirePositive(failureStateRetention, "failureStateRetention");
    if (maxFailureCooldown.compareTo(initialFailureCooldown) < 0) {
      throw new IllegalArgumentException(
          "maxFailureCooldown must not be shorter than initialFailureCooldown");
    }
    if (failureStateRetention.compareTo(maxFailureCooldown) < 0) {
      throw new IllegalArgumentException(
          "failureStateRetention must not be shorter than maxFailureCooldown");
    }
    if (maxTrackedFailureAccounts < 1) {
      throw new IllegalArgumentException("maxTrackedFailureAccounts must be positive");
    }
    this.maxTrackedFailureAccounts = maxTrackedFailureAccounts;
    globalPermits = new Semaphore(maxConcurrentCalls, true);
  }

  <T> T execute(Account.Id accountId, Operation<T> operation)
      throws OpenAiBusyException, OpenAiException {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(operation, "operation");

    lock.lock();
    try {
      Instant now = clock.instant();
      pruneExpiredFailureStates(now);
      FailureState failureState = failureStates.get(accountId);
      if ((failureState != null && failureState.isCoolingDownAt(now))
          || activeAccounts.contains(accountId)
          || !tryAcquireGlobalPermit()) {
        throw new OpenAiBusyException();
      }
      activeAccounts.add(accountId);
    } finally {
      lock.unlock();
    }

    boolean succeeded = false;
    OpenAiException upstreamFailure = null;
    try {
      T result = operation.run();
      succeeded = true;
      return result;
    } catch (OpenAiException e) {
      upstreamFailure = e;
      throw e;
    } finally {
      lock.lock();
      try {
        if (succeeded) {
          failureStates.remove(accountId);
        } else if (upstreamFailure != null) {
          recordFailure(accountId, clock.instant());
        }
        activeAccounts.remove(accountId);
        globalPermits.release();
      } finally {
        lock.unlock();
      }
    }
  }

  private boolean tryAcquireGlobalPermit() {
    try {
      // Timed zero-wait acquisition honors the semaphore's fairness setting.
      return globalPermits.tryAcquire(0, TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private void recordFailure(Account.Id accountId, Instant now) {
    pruneExpiredFailureStates(now);
    FailureState previous = failureStates.remove(accountId);
    int consecutiveFailures = incrementFailures(previous);
    Duration cooldown = cooldownFor(consecutiveFailures);
    failureStates.put(
        accountId,
        new FailureState(consecutiveFailures, now.plus(cooldown), now.plus(failureStateRetention)));
    trimFailureStatesToBound();
  }

  private Duration cooldownFor(int consecutiveFailures) {
    Duration cooldown = initialFailureCooldown;
    for (int failure = 1;
        failure < consecutiveFailures && cooldown.compareTo(maxFailureCooldown) < 0;
        failure++) {
      Duration room = maxFailureCooldown.minus(cooldown);
      cooldown = cooldown.compareTo(room) >= 0 ? maxFailureCooldown : cooldown.plus(cooldown);
    }
    return cooldown;
  }

  private void pruneExpiredFailureStates(Instant now) {
    Iterator<FailureState> states = failureStates.values().iterator();
    while (states.hasNext()) {
      if (!states.next().isExpiredAt(now)) {
        break;
      }
      states.remove();
    }
  }

  private void trimFailureStatesToBound() {
    Iterator<Account.Id> accounts = failureStates.keySet().iterator();
    while (failureStates.size() > maxTrackedFailureAccounts && accounts.hasNext()) {
      accounts.next();
      accounts.remove();
    }
  }

  private static Duration requirePositive(Duration duration, String name) {
    Objects.requireNonNull(duration, name);
    if (duration.isNegative() || duration.isZero()) {
      throw new IllegalArgumentException(name + " must be positive");
    }
    return duration;
  }

  private static int incrementFailures(FailureState previous) {
    if (previous == null) {
      return 1;
    }
    return previous.consecutiveFailures() == Integer.MAX_VALUE
        ? Integer.MAX_VALUE
        : previous.consecutiveFailures() + 1;
  }
}
