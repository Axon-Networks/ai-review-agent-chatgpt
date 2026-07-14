// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SiteOpenAiGovernorTest {
  private static final Account.Id FIRST = Account.id(1000001);
  private static final Account.Id SECOND = Account.id(1000002);
  private static final long RESERVATION = SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION;

  @Test
  void perUserCredentialsBypassSiteFundedQuotasAndCircuit() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor = governor(settings(1, 1, RESERVATION, RESERVATION), clock);
    OpenAiCredentialProvider.Credential credential = perUserCredential("sk-user", FIRST);

    for (int request = 0; request < 3; request++) {
      try (SiteOpenAiGovernor.Admission admission = governor.admitReview(credential, FIRST)) {
        admission.succeeded(usage(100));
      }
    }
  }

  @Test
  void enforcesAtomicPerUserAndSharedRollingRequestLimits() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor perUserGovernor =
        governor(settings(10, 1, RESERVATION * 10, RESERVATION * 2), clock);
    OpenAiCredentialProvider.Credential credential = siteCredential("sk-site");

    complete(perUserGovernor.admitReview(credential, FIRST), usage(10));
    assertThrows(OpenAiBusyException.class, () -> perUserGovernor.admitReview(credential, FIRST));

    SiteOpenAiGovernor siteGovernor =
        governor(settings(1, 10, RESERVATION * 2, RESERVATION * 2), clock);
    complete(siteGovernor.admitReview(credential, FIRST), usage(10));
    assertThrows(OpenAiBusyException.class, () -> siteGovernor.admitReview(credential, SECOND));

    clock.advance(Duration.ofMinutes(61));
    assertDoesNotThrow(() -> complete(siteGovernor.admitReview(credential, SECOND), usage(10)));
  }

  @Test
  void reservesWorstCaseTokensThenReconcilesKnownUsage() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor =
        governor(settings(10, 10, RESERVATION * 2, RESERVATION + 100), clock);
    OpenAiCredentialProvider.Credential credential = siteCredential("sk-site");

    complete(governor.admitReview(credential, FIRST), usage(100));
    complete(governor.admitReview(credential, FIRST), usage(100));

    SiteOpenAiGovernor unknownGovernor =
        governor(settings(10, 10, RESERVATION * 2, RESERVATION), clock);
    complete(unknownGovernor.admitReview(credential, FIRST), OpenAiGateway.Usage.unknown());
    assertThrows(OpenAiBusyException.class, () -> unknownGovernor.admitReview(credential, FIRST));
  }

  @Test
  void rateLimitOpensCredentialScopedCircuitButRequestErrorsDoNot() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor = governor(defaultSettings(), clock);
    OpenAiCredentialProvider.Credential credential = siteCredential("sk-site");

    fail(
        governor.admitModelCall(credential),
        new OpenAiException(
            429, "rate limited", OpenAiException.FailureKind.RATE_LIMIT, Duration.ofSeconds(30)));
    assertThrows(OpenAiBusyException.class, () -> governor.admitModelCall(credential));

    clock.advance(Duration.ofSeconds(31));
    assertDoesNotThrow(() -> complete(governor.admitModelCall(credential), null));

    fail(governor.admitModelCall(credential), new OpenAiException(422, "refused"));
    assertDoesNotThrow(() -> complete(governor.admitModelCall(credential), null));
  }

  @Test
  void siteKeyRotationDoesNotClearSharedRateLimitCooldown() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor = governor(defaultSettings(), clock);
    OpenAiCredentialProvider.Credential oldCredential = siteCredential("sk-old-site");

    fail(
        governor.admitModelCall(oldCredential),
        new OpenAiException(
            429, "rate limited", OpenAiException.FailureKind.RATE_LIMIT, Duration.ofSeconds(30)));

    OpenAiCredentialProvider.Credential rotated = siteCredential("sk-new-site");
    assertThrows(OpenAiBusyException.class, () -> governor.admitModelCall(rotated));
    clock.advance(Duration.ofSeconds(30));
    assertDoesNotThrow(() -> complete(governor.admitModelCall(rotated), null));
  }

  @Test
  void successFromAnAlreadyAdmittedCallDoesNotEraseANewerCircuitFailure() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor = governor(defaultSettings(), clock);
    OpenAiCredentialProvider.Credential credential = siteCredential("sk-site");
    SiteOpenAiGovernor.Admission failing = governor.admitModelCall(credential);
    SiteOpenAiGovernor.Admission concurrentSuccess = governor.admitModelCall(credential);

    fail(failing, new OpenAiException(429, "rate limited"));
    complete(concurrentSuccess, null);

    assertThrows(OpenAiBusyException.class, () -> governor.admitModelCall(credential));
  }

  @Test
  void inFlightOldKeyRateLimitStillOpensTheSharedCircuitAfterRotation() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor = governor(defaultSettings(), clock);
    OpenAiCredentialProvider.Credential oldCredential = siteCredential("sk-old-site");
    SiteOpenAiGovernor.Admission oldCall = governor.admitModelCall(oldCredential);

    OpenAiCredentialProvider.Credential rotated = siteCredential("sk-new-site");
    complete(governor.admitModelCall(rotated), null);
    fail(oldCall, new OpenAiException(429, "rate limited"));

    assertThrows(OpenAiBusyException.class, () -> governor.admitModelCall(rotated));
  }

  @Test
  void credentialFailureStaysLatchedUntilTheSiteKeyChanges() throws Exception {
    MutableClock clock = new MutableClock();
    SiteOpenAiGovernor governor = governor(defaultSettings(), clock);
    OpenAiCredentialProvider.Credential oldCredential = siteCredential("sk-old-site");

    fail(governor.admitModelCall(oldCredential), new OpenAiException(401, "invalid key"));
    clock.advance(Duration.ofHours(1));
    assertThrows(OpenAiBusyException.class, () -> governor.admitModelCall(oldCredential));

    OpenAiCredentialProvider.Credential rotated = siteCredential("sk-new-site");
    assertDoesNotThrow(() -> complete(governor.admitModelCall(rotated), null));
  }

  private static SiteOpenAiGovernor governor(PluginSettings settings, Clock clock) {
    return new SiteOpenAiGovernor(settings, clock, 4, Duration.ofSeconds(5), Duration.ofMinutes(5));
  }

  private static PluginSettings defaultSettings() {
    return settings(100, 10, RESERVATION * 100, RESERVATION * 10);
  }

  private static PluginSettings settings(
      int siteRequests, int userRequests, long siteTokens, long userTokens) {
    return new PluginSettings(
        PluginSettings.CredentialMode.SITE, siteRequests, userRequests, siteTokens, userTokens);
  }

  private static OpenAiGateway.Usage usage(long total) {
    return OpenAiGateway.Usage.known(total, 0, 0, 0, total);
  }

  private static void complete(SiteOpenAiGovernor.Admission admission, OpenAiGateway.Usage usage) {
    try (admission) {
      admission.succeeded(usage);
    }
  }

  private static void fail(SiteOpenAiGovernor.Admission admission, OpenAiException failure) {
    try (admission) {
      admission.failed(failure);
    }
  }

  private static OpenAiCredentialProvider.Credential siteCredential(String key) {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.getSite()).thenReturn(Optional.of(key));
    return new OpenAiCredentialProvider(store, PluginSettings.siteDefaults())
        .get(FIRST)
        .orElseThrow();
  }

  private static OpenAiCredentialProvider.Credential perUserCredential(
      String key, Account.Id accountId) {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.get(accountId)).thenReturn(Optional.of(key));
    return new OpenAiCredentialProvider(store, PluginSettings.perUserDefaults())
        .get(accountId)
        .orElseThrow();
  }

  private static final class MutableClock extends Clock {
    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }
  }
}
