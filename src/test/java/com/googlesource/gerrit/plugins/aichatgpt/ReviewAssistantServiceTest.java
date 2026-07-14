// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ReviewAssistantServiceTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);
  private static final Account.Id OTHER_ACCOUNT_ID = Account.id(1000002);
  private static final Account.Id THIRD_ACCOUNT_ID = Account.id(1000003);
  private static final Duration MODEL_CACHE_TTL = Duration.ofMinutes(5);
  private static final Duration SHORT_COOLDOWN = Duration.ofMillis(1);

  private ApiKeyStore keyStore;
  private OpenAiGateway openAi;
  private ModelPolicy modelPolicy;
  private OpenAiCallLimiter limiter;
  private MutableClock clock;
  private ReviewAssistantService service;

  @BeforeEach
  void setUp() {
    keyStore = Mockito.mock(ApiKeyStore.class);
    openAi = Mockito.mock(OpenAiGateway.class);
    modelPolicy = new ModelPolicy(Set.of());
    clock = new MutableClock(Instant.parse("2026-07-14T00:00:00Z"));
    limiter =
        Mockito.spy(
            new OpenAiCallLimiter(
                2, clock, SHORT_COOLDOWN, SHORT_COOLDOWN, Duration.ofMinutes(1), 100));
    service = newService(modelPolicy, limiter, 100);
  }

  @Test
  void reportsUnconfiguredWithoutCallingOpenAi() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.empty());

    ReviewAssistantService.Models models = service.models(ACCOUNT_ID);

    assertFalse(models.configured());
    assertTrue(models.models().isEmpty());
    verify(openAi, never()).listModels(any(), any());
    verify(limiter, never()).execute(eq(ACCOUNT_ID), any());
  }

  @Test
  void returnsOnlyDistinctSortedModelsAllowedByPolicy() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any()))
        .thenReturn(List.of("gpt-5.6-terra", "gpt-5.6", "gpt-5.6", "gpt-image-1", "o3"));
    service = newService(new ModelPolicy(Set.of("gpt-5.6", "gpt-5.6-terra")), limiter, 100);

    ReviewAssistantService.Models models = service.models(ACCOUNT_ID);

    assertTrue(models.configured());
    assertEquals(List.of("gpt-5.6", "gpt-5.6-terra"), models.models());
  }

  @Test
  void cachesModelDiscoveryForTheSameAccountAndCredential() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any())).thenReturn(List.of("gpt-5.6"));

    assertEquals(List.of("gpt-5.6"), service.models(ACCOUNT_ID).models());
    assertEquals(List.of("gpt-5.6"), service.models(ACCOUNT_ID).models());

    verify(openAi, times(1)).listModels(eq("sk-secret"), any());
  }

  @Test
  void refreshesModelDiscoveryWhenTheCacheExpires() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any()))
        .thenReturn(List.of("gpt-5.6"), List.of("gpt-5.6", "gpt-5.6-sol"));

    assertEquals(List.of("gpt-5.6"), service.models(ACCOUNT_ID).models());
    clock.advance(MODEL_CACHE_TTL);
    assertEquals(List.of("gpt-5.6", "gpt-5.6-sol"), service.models(ACCOUNT_ID).models());

    verify(openAi, times(2)).listModels(eq("sk-secret"), any());
  }

  @Test
  void refreshesModelDiscoveryAfterCredentialRotation() throws Exception {
    when(keyStore.get(ACCOUNT_ID))
        .thenReturn(Optional.of("sk-old-secret"), Optional.of("sk-new-secret"));
    when(openAi.listModels(eq("sk-old-secret"), any())).thenReturn(List.of("gpt-4.1"));
    when(openAi.listModels(eq("sk-new-secret"), any())).thenReturn(List.of("gpt-5.6"));

    assertEquals(List.of("gpt-4.1"), service.models(ACCOUNT_ID).models());
    assertEquals(List.of("gpt-5.6"), service.models(ACCOUNT_ID).models());

    verify(openAi).listModels(eq("sk-old-secret"), any());
    verify(openAi).listModels(eq("sk-new-secret"), any());
  }

  @Test
  void doesNotShareCachedDiscoveryBetweenAccountsWithTheSameCredential() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-shared"));
    when(keyStore.get(OTHER_ACCOUNT_ID)).thenReturn(Optional.of("sk-shared"));
    when(openAi.listModels(eq("sk-shared"), any()))
        .thenReturn(List.of("gpt-4.1"), List.of("gpt-5.6"));

    assertEquals(List.of("gpt-4.1"), service.models(ACCOUNT_ID).models());
    assertEquals(List.of("gpt-5.6"), service.models(OTHER_ACCOUNT_ID).models());

    verify(openAi, times(2)).listModels(eq("sk-shared"), any());
  }

  @Test
  void failedDiscoveryIsNotCachedAndGetsAccountLocalBackoff() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any()))
        .thenThrow(new OpenAiException(502, "temporary failure"))
        .thenReturn(List.of("gpt-5.6"));

    assertThrows(OpenAiException.class, () -> service.models(ACCOUNT_ID));
    assertThrows(OpenAiBusyException.class, () -> service.models(ACCOUNT_ID));
    clock.advance(SHORT_COOLDOWN);
    assertEquals(List.of("gpt-5.6"), service.models(ACCOUNT_ID).models());

    verify(openAi, times(2)).listModels(eq("sk-secret"), any());
  }

  @Test
  void rejectsDisallowedModelBeforeReadingTheKeyOrBuildingContext() throws Exception {
    AtomicBoolean promptBuilt = new AtomicBoolean();

    assertThrows(
        ReviewValidationException.class,
        () ->
            service.review(
                ACCOUNT_ID,
                "o3",
                deadline(),
                ignored -> {
                  promptBuilt.set(true);
                  return "prompt";
                }));

    assertFalse(promptBuilt.get());
    verify(keyStore, never()).get(any());
    verify(limiter, never()).execute(eq(ACCOUNT_ID), any());
  }

  @Test
  void rejectsAModelThatTheAccountCannotUseBeforeBuildingContext() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any())).thenReturn(List.of("gpt-4.1"));
    AtomicBoolean promptBuilt = new AtomicBoolean();

    ReviewValidationException error =
        assertThrows(
            ReviewValidationException.class,
            () ->
                service.review(
                    ACCOUNT_ID,
                    "gpt-5.6",
                    deadline(),
                    ignored -> {
                      promptBuilt.set(true);
                      return "prompt";
                    }));

    assertEquals("Unsupported OpenAI model", error.getMessage());
    assertFalse(promptBuilt.get());
    verify(openAi, never()).review(any(), any(), any(), any());
  }

  @Test
  void requiresAConfiguredKeyBeforeAdmissionOrContextConstruction() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.empty());
    AtomicBoolean promptBuilt = new AtomicBoolean();

    assertThrows(
        ApiKeyNotConfiguredException.class,
        () ->
            service.review(
                ACCOUNT_ID,
                "gpt-5.6",
                deadline(),
                ignored -> {
                  promptBuilt.set(true);
                  return "prompt";
                }));

    assertFalse(promptBuilt.get());
    verify(limiter, never()).execute(eq(ACCOUNT_ID), any());
    verify(openAi, never()).listModels(any(), any());
  }

  @Test
  void acquiresOnePermitBeforeContextAndHoldsItThroughTheReview() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any())).thenReturn(List.of("gpt-5.6"));
    when(openAi.review(eq("sk-secret"), eq("gpt-5.6"), eq("Review\nthis patch"), any()))
        .thenReturn("Looks good");

    assertEquals(
        "Looks good",
        service.review(ACCOUNT_ID, "gpt-5.6", deadline(), ignored -> "Review\nthis patch"));

    verify(openAi).review(eq("sk-secret"), eq("gpt-5.6"), eq("Review\nthis patch"), any());
    verify(limiter, times(1)).execute(eq(ACCOUNT_ID), any());
  }

  @Test
  void busyCapacityRejectsBeforeModelDiscoveryOrContextConstruction() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    OpenAiCallLimiter rejectingLimiter = Mockito.mock(OpenAiCallLimiter.class);
    when(rejectingLimiter.execute(eq(ACCOUNT_ID), any())).thenThrow(new OpenAiBusyException());
    service = newService(modelPolicy, rejectingLimiter, 100);
    AtomicBoolean promptBuilt = new AtomicBoolean();

    assertThrows(
        OpenAiBusyException.class,
        () ->
            service.review(
                ACCOUNT_ID,
                "gpt-5.6",
                deadline(),
                ignored -> {
                  promptBuilt.set(true);
                  return "prompt";
                }));

    assertFalse(promptBuilt.get());
    verify(openAi, never()).listModels(any(), any());
  }

  @Test
  void sharesOneShrinkingDeadlineAcrossDiscoveryContextAndReview() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    AtomicLong now = new AtomicLong();
    ReviewDeadline deadline = ReviewDeadline.start(Duration.ofSeconds(10), now::get);
    when(openAi.listModels(eq("sk-secret"), any()))
        .thenAnswer(
            invocation -> {
              assertEquals(Duration.ofSeconds(10), invocation.<Duration>getArgument(1));
              now.addAndGet(Duration.ofSeconds(4).toNanos());
              return List.of("gpt-5.6");
            });
    when(openAi.review(eq("sk-secret"), eq("gpt-5.6"), eq("prompt"), any()))
        .thenAnswer(
            invocation -> {
              assertEquals(Duration.ofSeconds(3), invocation.<Duration>getArgument(3));
              return "review";
            });

    String result =
        service.review(
            ACCOUNT_ID,
            "gpt-5.6",
            deadline,
            ignored -> {
              now.addAndGet(Duration.ofSeconds(3).toNanos());
              return "prompt";
            });

    assertEquals("review", result);
  }

  @Test
  void neverStartsOpenAiReviewAfterContextConsumesTheDeadline() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-secret"));
    when(openAi.listModels(eq("sk-secret"), any())).thenReturn(List.of("gpt-5.6"));
    AtomicLong now = new AtomicLong();
    ReviewDeadline deadline = ReviewDeadline.start(Duration.ofSeconds(1), now::get);

    OpenAiException error =
        assertThrows(
            OpenAiException.class,
            () ->
                service.review(
                    ACCOUNT_ID,
                    "gpt-5.6",
                    deadline,
                    ignored -> {
                      now.set(Duration.ofSeconds(2).toNanos());
                      return "prompt";
                    }));

    assertEquals(504, error.statusCode());
    verify(openAi, never()).review(any(), any(), any(), any());
  }

  @Test
  void modelCacheIsBoundedPerAccountAndEvictsTheOldestEntry() throws Exception {
    service = newService(modelPolicy, limiter, 2);
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("key-one"));
    when(keyStore.get(OTHER_ACCOUNT_ID)).thenReturn(Optional.of("key-two"));
    when(keyStore.get(THIRD_ACCOUNT_ID)).thenReturn(Optional.of("key-three"));
    when(openAi.listModels(any(), any())).thenReturn(List.of("gpt-5.6"));

    service.models(ACCOUNT_ID);
    service.models(OTHER_ACCOUNT_ID);
    service.models(THIRD_ACCOUNT_ID);

    assertEquals(2, service.cachedModelAccountCount());
    service.models(ACCOUNT_ID);
    verify(openAi, times(4)).listModels(any(), any());
  }

  @Test
  void accessingTheCachePrunesExpiredEntriesForIdleAccounts() throws Exception {
    when(keyStore.get(ACCOUNT_ID)).thenReturn(Optional.of("key-one"));
    when(keyStore.get(OTHER_ACCOUNT_ID)).thenReturn(Optional.of("key-two"));
    when(openAi.listModels(any(), any())).thenReturn(List.of("gpt-5.6"));

    service.models(ACCOUNT_ID);
    clock.advance(MODEL_CACHE_TTL);
    service.models(OTHER_ACCOUNT_ID);

    assertEquals(1, service.cachedModelAccountCount());
  }

  @Test
  void siteModeSharesDiscoveryAndSendsKeyedAttributionWithUsage() throws Exception {
    byte[] safetyKey = new byte[32];
    Arrays.fill(safetyKey, (byte) 9);
    when(keyStore.getSite()).thenReturn(Optional.of("sk-site"));
    when(keyStore.getSafetyIdentifierKey()).thenReturn(Optional.of(safetyKey));
    when(openAi.listModelsSingleAttempt(eq("sk-site"), any())).thenReturn(List.of("gpt-5.6"));
    when(openAi.reviewWithUsageSingleAttempt(
            eq("sk-site"), eq("gpt-5.6"), eq("prompt"), any(), any()))
        .thenReturn(
            new OpenAiGateway.ReviewResponse(
                "site review", OpenAiGateway.Usage.known(100, 10, 20, 5, 120)));
    PluginSettings settings =
        new PluginSettings(
            PluginSettings.CredentialMode.SITE,
            100,
            10,
            SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION * 100,
            SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION * 10);
    OpenAiCredentialProvider credentials = new OpenAiCredentialProvider(keyStore, settings);
    SafetyIdentifier identifiers = new SafetyIdentifier(keyStore, settings);
    SiteOpenAiGovernor governor =
        new SiteOpenAiGovernor(settings, clock, 4, Duration.ofSeconds(5), Duration.ofMinutes(5));
    service =
        new ReviewAssistantService(
            credentials,
            openAi,
            modelPolicy,
            limiter,
            identifiers,
            governor,
            clock,
            MODEL_CACHE_TTL,
            100,
            100);

    assertEquals(List.of("gpt-5.6"), service.models(ACCOUNT_ID).models());
    assertEquals(List.of("gpt-5.6"), service.models(OTHER_ACCOUNT_ID).models());
    assertEquals(
        "site review",
        service.review(OTHER_ACCOUNT_ID, "gpt-5.6", deadline(), ignored -> "prompt"));

    verify(openAi, times(1)).listModelsSingleAttempt(eq("sk-site"), any());
    org.mockito.ArgumentCaptor<String> identifier =
        org.mockito.ArgumentCaptor.forClass(String.class);
    verify(openAi)
        .reviewWithUsageSingleAttempt(
            eq("sk-site"), eq("gpt-5.6"), eq("prompt"), identifier.capture(), any());
    assertTrue(identifier.getValue().matches("[A-Za-z0-9_-]{43}"));
  }

  @Test
  void siteQuotaStopsASecondReviewBeforeThePaidGatewayCall() throws Exception {
    byte[] safetyKey = new byte[32];
    Arrays.fill(safetyKey, (byte) 7);
    when(keyStore.getSite()).thenReturn(Optional.of("sk-site"));
    when(keyStore.getSafetyIdentifierKey()).thenReturn(Optional.of(safetyKey));
    when(openAi.listModelsSingleAttempt(eq("sk-site"), any())).thenReturn(List.of("gpt-5.6"));
    when(openAi.reviewWithUsageSingleAttempt(
            eq("sk-site"), eq("gpt-5.6"), eq("prompt"), any(), any()))
        .thenReturn(
            new OpenAiGateway.ReviewResponse(
                "site review", OpenAiGateway.Usage.known(100, 0, 20, 0, 120)));
    PluginSettings settings =
        new PluginSettings(
            PluginSettings.CredentialMode.SITE,
            1,
            1,
            SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION,
            SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION);
    OpenAiCredentialProvider credentials = new OpenAiCredentialProvider(keyStore, settings);
    service =
        new ReviewAssistantService(
            credentials,
            openAi,
            modelPolicy,
            limiter,
            new SafetyIdentifier(keyStore, settings),
            new SiteOpenAiGovernor(
                settings, clock, 4, Duration.ofSeconds(5), Duration.ofMinutes(5)),
            clock,
            MODEL_CACHE_TTL,
            100,
            100);

    assertEquals(
        "site review", service.review(ACCOUNT_ID, "gpt-5.6", deadline(), ignored -> "prompt"));
    assertThrows(
        OpenAiBusyException.class,
        () -> service.review(ACCOUNT_ID, "gpt-5.6", deadline(), ignored -> "prompt"));

    verify(openAi, times(1))
        .reviewWithUsageSingleAttempt(eq("sk-site"), eq("gpt-5.6"), eq("prompt"), any(), any());
  }

  private ReviewAssistantService newService(
      ModelPolicy policy, OpenAiCallLimiter callLimiter, int maxCacheEntries) {
    return new ReviewAssistantService(
        keyStore, openAi, policy, callLimiter, clock, MODEL_CACHE_TTL, 100, maxCacheEntries);
  }

  private static ReviewDeadline deadline() {
    return ReviewDeadline.start(Duration.ofSeconds(105));
  }

  private static final class MutableClock extends Clock {
    private Instant instant;

    private MutableClock(Instant instant) {
      this.instant = instant;
    }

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
