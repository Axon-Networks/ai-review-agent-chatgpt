// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Per-JVM admission, rolling quotas, and shared circuit state for site funding. */
@Singleton
final class SiteOpenAiGovernor {
  static final int DEFAULT_MAX_CONCURRENT_SITE_CALLS = 4;
  static final Duration DEFAULT_INITIAL_COOLDOWN = Duration.ofSeconds(5);
  static final Duration DEFAULT_MAX_COOLDOWN = Duration.ofMinutes(5);
  static final Duration QUOTA_WINDOW = Duration.ofHours(1);
  static final long REVIEW_TOKEN_RESERVATION =
      (long) ReviewAssistantService.DEFAULT_MAX_PROMPT_CHARACTERS * 4
          + OpenAiClient.MAX_OUTPUT_TOKENS
          + 4_096L;

  private static final String CAPACITY_MESSAGE = "Site OpenAI capacity is busy; try again shortly";
  private static final String QUOTA_MESSAGE =
      "Site OpenAI review quota is exhausted; try again later";
  private static final String CIRCUIT_MESSAGE =
      "Site OpenAI credential is temporarily unavailable; try again later";
  private static final String CREDENTIAL_MESSAGE =
      "Site OpenAI credential needs administrator attention";

  private static final class QuotaEvent {
    private final Account.Id accountId;
    private final Instant admittedAt;
    private long chargedTokens;

    private QuotaEvent(Account.Id accountId, Instant admittedAt) {
      this.accountId = accountId;
      this.admittedAt = admittedAt;
      chargedTokens = REVIEW_TOKEN_RESERVATION;
    }
  }

  static final class Admission implements AutoCloseable {
    private final SiteOpenAiGovernor governor;
    private final OpenAiCredentialProvider.Credential credential;
    private final QuotaEvent quotaEvent;
    private final boolean site;
    private final long circuitGeneration;
    private boolean terminal;
    private boolean closed;

    private Admission(
        SiteOpenAiGovernor governor,
        OpenAiCredentialProvider.Credential credential,
        QuotaEvent quotaEvent,
        boolean site,
        long circuitGeneration) {
      this.governor = governor;
      this.credential = credential;
      this.quotaEvent = quotaEvent;
      this.site = site;
      this.circuitGeneration = circuitGeneration;
    }

    void succeeded(OpenAiGateway.Usage usage) {
      if (terminal) {
        return;
      }
      terminal = true;
      if (site) {
        governor.recordSuccess(credential, quotaEvent, usage, circuitGeneration);
      }
    }

    void failed(OpenAiException failure) {
      if (terminal) {
        return;
      }
      terminal = true;
      if (site) {
        governor.recordFailure(credential, failure);
      }
    }

    @Override
    public void close() {
      if (!closed) {
        closed = true;
        if (site) {
          governor.sitePermits.release();
        }
      }
    }
  }

  private final PluginSettings settings;
  private final Clock clock;
  private final Semaphore sitePermits;
  private final Duration initialCooldown;
  private final Duration maxCooldown;
  private final Object lock = new Object();
  private final Deque<QuotaEvent> quotaEvents = new ArrayDeque<>();

  private String circuitCredentialVersion;
  private int transientFailures;
  private Instant retryAt;
  private boolean credentialFailureLatched;
  private long circuitGeneration;

  @Inject
  SiteOpenAiGovernor(PluginSettings settings) {
    this(
        settings,
        Clock.systemUTC(),
        DEFAULT_MAX_CONCURRENT_SITE_CALLS,
        DEFAULT_INITIAL_COOLDOWN,
        DEFAULT_MAX_COOLDOWN);
  }

  SiteOpenAiGovernor(
      PluginSettings settings,
      Clock clock,
      int maxConcurrentSiteCalls,
      Duration initialCooldown,
      Duration maxCooldown) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.clock = Objects.requireNonNull(clock, "clock");
    if (maxConcurrentSiteCalls < 1) {
      throw new IllegalArgumentException("maxConcurrentSiteCalls must be positive");
    }
    this.initialCooldown = requirePositive(initialCooldown, "initialCooldown");
    this.maxCooldown = requirePositive(maxCooldown, "maxCooldown");
    if (maxCooldown.compareTo(initialCooldown) < 0) {
      throw new IllegalArgumentException("maxCooldown must not be shorter than initialCooldown");
    }
    sitePermits = new Semaphore(maxConcurrentSiteCalls, true);
  }

  Admission admitReview(OpenAiCredentialProvider.Credential credential, Account.Id accountId)
      throws OpenAiBusyException {
    return admit(credential, Objects.requireNonNull(accountId, "accountId"), true);
  }

  Admission admitModelCall(OpenAiCredentialProvider.Credential credential)
      throws OpenAiBusyException {
    return admit(credential, null, false);
  }

  private Admission admit(
      OpenAiCredentialProvider.Credential credential, Account.Id accountId, boolean review)
      throws OpenAiBusyException {
    Objects.requireNonNull(credential, "credential");
    if (!credential.shared()) {
      return new Admission(this, credential, null, false, 0);
    }
    if (!tryAcquireSitePermit()) {
      throw new OpenAiBusyException(CAPACITY_MESSAGE);
    }

    boolean admitted = false;
    try {
      QuotaEvent event;
      long admittedGeneration;
      synchronized (lock) {
        Instant now = clock.instant();
        String version = credentialVersion(credential.apiKey());
        rotateCircuitIfNeeded(version);
        if (credentialFailureLatched) {
          throw new OpenAiBusyException(CREDENTIAL_MESSAGE);
        }
        if (retryAt != null && now.isBefore(retryAt)) {
          throw new OpenAiBusyException(CIRCUIT_MESSAGE);
        }
        event = review ? admitQuota(accountId, now) : null;
        admittedGeneration = circuitGeneration;
      }
      admitted = true;
      return new Admission(this, credential, event, true, admittedGeneration);
    } finally {
      if (!admitted) {
        sitePermits.release();
      }
    }
  }

  private QuotaEvent admitQuota(Account.Id accountId, Instant now) throws OpenAiBusyException {
    pruneQuota(now);
    int siteRequests = 0;
    int userRequests = 0;
    long siteTokens = 0;
    long userTokens = 0;
    for (QuotaEvent event : quotaEvents) {
      siteRequests++;
      siteTokens = saturatedAdd(siteTokens, event.chargedTokens);
      if (event.accountId.equals(accountId)) {
        userRequests++;
        userTokens = saturatedAdd(userTokens, event.chargedTokens);
      }
    }
    if (siteRequests >= settings.siteMaxRequestsPerHour()
        || userRequests >= settings.siteMaxRequestsPerUserPerHour()
        || wouldExceed(siteTokens, REVIEW_TOKEN_RESERVATION, settings.siteMaxTokensPerHour())
        || wouldExceed(
            userTokens, REVIEW_TOKEN_RESERVATION, settings.siteMaxTokensPerUserPerHour())) {
      throw new OpenAiBusyException(QUOTA_MESSAGE);
    }
    QuotaEvent event = new QuotaEvent(accountId, now);
    quotaEvents.addLast(event);
    return event;
  }

  private void recordSuccess(
      OpenAiCredentialProvider.Credential credential,
      QuotaEvent event,
      OpenAiGateway.Usage usage,
      long admittedGeneration) {
    synchronized (lock) {
      if (event != null && usage != null && usage.known()) {
        event.chargedTokens = usage.totalTokens();
      }
      if (credentialVersion(credential.apiKey()).equals(circuitCredentialVersion)
          && admittedGeneration == circuitGeneration
          && !credentialFailureLatched) {
        transientFailures = 0;
        retryAt = null;
      }
    }
  }

  private void recordFailure(
      OpenAiCredentialProvider.Credential credential, OpenAiException failure) {
    Objects.requireNonNull(failure, "failure");
    if (!failure.tripsSharedCircuit()) {
      return;
    }
    synchronized (lock) {
      String version = credentialVersion(credential.apiKey());
      if (!version.equals(circuitCredentialVersion)
          && failure.failureKind() == OpenAiException.FailureKind.CREDENTIAL) {
        return;
      }
      circuitGeneration++;
      if (failure.failureKind() == OpenAiException.FailureKind.CREDENTIAL) {
        credentialFailureLatched = true;
        retryAt = null;
        return;
      }
      transientFailures =
          transientFailures == Integer.MAX_VALUE ? Integer.MAX_VALUE : transientFailures + 1;
      Duration cooldown = exponentialCooldown(transientFailures);
      Duration advised = failure.retryAfter().orElse(Duration.ZERO);
      if (advised.compareTo(cooldown) > 0) {
        cooldown = advised.compareTo(maxCooldown) > 0 ? maxCooldown : advised;
      }
      retryAt = clock.instant().plus(cooldown);
    }
  }

  private void rotateCircuitIfNeeded(String version) {
    if (version.equals(circuitCredentialVersion)) {
      return;
    }
    circuitCredentialVersion = version;
    // Authentication failures are tied to a particular secret. Rate-limit and
    // upstream-health cooldowns are shared project state and must survive key
    // rotation, otherwise rotation could create a burst against the same
    // OpenAI project while it is still unhealthy or throttled.
    credentialFailureLatched = false;
  }

  private Duration exponentialCooldown(int failures) {
    Duration cooldown = initialCooldown;
    for (int failure = 1; failure < failures && cooldown.compareTo(maxCooldown) < 0; failure++) {
      Duration room = maxCooldown.minus(cooldown);
      cooldown = cooldown.compareTo(room) >= 0 ? maxCooldown : cooldown.plus(cooldown);
    }
    return cooldown;
  }

  private void pruneQuota(Instant now) {
    Instant cutoff = now.minus(QUOTA_WINDOW);
    while (!quotaEvents.isEmpty() && !quotaEvents.getFirst().admittedAt.isAfter(cutoff)) {
      quotaEvents.removeFirst();
    }
  }

  private boolean tryAcquireSitePermit() {
    try {
      return sitePermits.tryAcquire(0, TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static boolean wouldExceed(long current, long addition, long limit) {
    return current > limit || addition > limit - current;
  }

  private static long saturatedAdd(long left, long right) {
    return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
  }

  private static String credentialVersion(String apiKey) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(apiKey.getBytes(StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static Duration requirePositive(Duration value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(name + " must be positive");
    }
    return value;
  }
}
