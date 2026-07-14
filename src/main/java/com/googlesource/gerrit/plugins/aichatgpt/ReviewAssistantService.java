// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.common.flogger.FluentLogger;
import com.google.gerrit.entities.Account;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Coordinates account-scoped credentials, model policy, context admission, and OpenAI calls. */
@Singleton
class ReviewAssistantService {
  private static final FluentLogger logger = FluentLogger.forEnclosingClass();
  static final int DEFAULT_MAX_PROMPT_CHARACTERS = ChangePromptBuilder.MAX_PROMPT_CHARACTERS;
  static final Duration DEFAULT_MODEL_CACHE_TTL = Duration.ofMinutes(5);
  static final int DEFAULT_MAX_MODEL_CACHE_ENTRIES = 512;

  @FunctionalInterface
  interface PromptSupplier {
    String build(ReviewDeadline deadline) throws OpenAiException;
  }

  record Models(boolean configured, List<String> models) {
    Models {
      models = List.copyOf(models);
    }
  }

  private record CachedModels(
      String credentialFingerprint, Instant expiresAt, List<String> models) {
    private CachedModels {
      models = List.copyOf(models);
    }

    private boolean matches(String fingerprint, Instant instant) {
      return credentialFingerprint.equals(fingerprint) && instant.isBefore(expiresAt);
    }

    private boolean isExpiredAt(Instant instant) {
      return !instant.isBefore(expiresAt);
    }
  }

  private record ReviewResult(String text, String validationError) {
    private static ReviewResult success(String text) {
      return new ReviewResult(text, null);
    }

    private static ReviewResult rejected(String validationError) {
      return new ReviewResult(null, validationError);
    }
  }

  private final OpenAiCredentialProvider credentials;
  private final OpenAiGateway openAi;
  private final ModelPolicy modelPolicy;
  private final OpenAiCallLimiter limiter;
  private final SafetyIdentifier safetyIdentifier;
  private final SiteOpenAiGovernor siteGovernor;
  private final Clock clock;
  private final Duration modelCacheTtl;
  private final int maxPromptCharacters;
  private final int maxModelCacheEntries;
  private final Object modelCacheLock = new Object();
  // Insertion order is expiry order because all entries use the same expire-after-write TTL.
  private final Map<OpenAiCredentialProvider.CacheIdentity, CachedModels> modelCache =
      new LinkedHashMap<>();
  private final java.util.Set<OpenAiCredentialProvider.CacheIdentity> activeModelDiscoveries =
      new HashSet<>();

  @Inject
  ReviewAssistantService(
      OpenAiCredentialProvider credentials,
      OpenAiClient openAi,
      ModelPolicy modelPolicy,
      OpenAiCallLimiter limiter,
      SafetyIdentifier safetyIdentifier,
      SiteOpenAiGovernor siteGovernor) {
    this(
        credentials,
        openAi,
        modelPolicy,
        limiter,
        safetyIdentifier,
        siteGovernor,
        Clock.systemUTC(),
        DEFAULT_MODEL_CACHE_TTL,
        DEFAULT_MAX_PROMPT_CHARACTERS,
        DEFAULT_MAX_MODEL_CACHE_ENTRIES);
  }

  ReviewAssistantService(
      ApiKeyStore keyStore,
      OpenAiGateway openAi,
      ModelPolicy modelPolicy,
      OpenAiCallLimiter limiter,
      Clock clock,
      Duration modelCacheTtl,
      int maxPromptCharacters,
      int maxModelCacheEntries) {
    this(
        new OpenAiCredentialProvider(keyStore, PluginSettings.perUserDefaults()),
        openAi,
        modelPolicy,
        limiter,
        new SafetyIdentifier(keyStore, PluginSettings.perUserDefaults()),
        new SiteOpenAiGovernor(PluginSettings.perUserDefaults()),
        clock,
        modelCacheTtl,
        maxPromptCharacters,
        maxModelCacheEntries);
  }

  ReviewAssistantService(
      OpenAiCredentialProvider credentials,
      OpenAiGateway openAi,
      ModelPolicy modelPolicy,
      OpenAiCallLimiter limiter,
      SafetyIdentifier safetyIdentifier,
      SiteOpenAiGovernor siteGovernor,
      Clock clock,
      Duration modelCacheTtl,
      int maxPromptCharacters,
      int maxModelCacheEntries) {
    if (modelCacheTtl == null || modelCacheTtl.isNegative() || modelCacheTtl.isZero()) {
      throw new IllegalArgumentException("modelCacheTtl must be positive");
    }
    if (maxPromptCharacters < 1) {
      throw new IllegalArgumentException("maxPromptCharacters must be positive");
    }
    if (maxModelCacheEntries < 1) {
      throw new IllegalArgumentException("maxModelCacheEntries must be positive");
    }
    this.credentials = Objects.requireNonNull(credentials);
    this.openAi = Objects.requireNonNull(openAi);
    this.modelPolicy = Objects.requireNonNull(modelPolicy);
    this.limiter = Objects.requireNonNull(limiter);
    this.safetyIdentifier = Objects.requireNonNull(safetyIdentifier);
    this.siteGovernor = Objects.requireNonNull(siteGovernor);
    this.clock = Objects.requireNonNull(clock);
    this.modelCacheTtl = modelCacheTtl;
    this.maxPromptCharacters = maxPromptCharacters;
    this.maxModelCacheEntries = maxModelCacheEntries;
  }

  Models models(Account.Id accountId) throws OpenAiBusyException, OpenAiException {
    Optional<OpenAiCredentialProvider.Credential> resolved = credentials.get(accountId);
    OpenAiCredentialProvider.CacheIdentity cacheIdentity = credentials.cacheIdentity(accountId);
    if (resolved.isEmpty()) {
      removeCachedModels(cacheIdentity);
      return new Models(false, List.of());
    }

    OpenAiCredentialProvider.Credential credential = resolved.get();
    String fingerprint = credentialFingerprint(credential.apiKey());
    Optional<List<String>> cached = cachedModels(cacheIdentity, fingerprint, clock.instant());
    if (cached.isPresent()) {
      return new Models(true, cached.get());
    }

    ReviewDeadline deadline = ReviewDeadline.start(OpenAiGateway.DEFAULT_OPERATION_BUDGET);
    List<String> discovered =
        limiter.execute(
            accountId,
            () -> {
              Optional<List<String>> afterAdmission =
                  cachedModels(cacheIdentity, fingerprint, clock.instant());
              return afterAdmission.isPresent()
                  ? afterAdmission.get()
                  : discoverAndCache(credential, cacheIdentity, fingerprint, deadline);
            });
    return new Models(true, discovered);
  }

  String review(
      Account.Id accountId, String model, ReviewDeadline deadline, PromptSupplier promptSupplier)
      throws ApiKeyNotConfiguredException,
          OpenAiBusyException,
          OpenAiException,
          ReviewValidationException {
    Objects.requireNonNull(deadline, "deadline");
    Objects.requireNonNull(promptSupplier, "promptSupplier");
    if (!modelPolicy.allows(model)) {
      throw new ReviewValidationException("Unsupported OpenAI model");
    }

    OpenAiCredentialProvider.Credential credential =
        credentials.get(accountId).orElseThrow(ApiKeyNotConfiguredException::new);
    OpenAiCredentialProvider.CacheIdentity cacheIdentity = credential.cacheIdentity();
    String fingerprint = credentialFingerprint(credential.apiKey());
    deadline.remainingOrThrow();

    ReviewResult result =
        limiter.execute(
            accountId,
            () -> {
              Optional<List<String>> cached =
                  cachedModels(cacheIdentity, fingerprint, clock.instant());
              List<String> discovered =
                  cached.isPresent()
                      ? cached.get()
                      : discoverAndCache(credential, cacheIdentity, fingerprint, deadline);
              if (!discovered.contains(model)) {
                return ReviewResult.rejected("Unsupported OpenAI model");
              }

              deadline.remainingOrThrow();
              String prompt = promptSupplier.build(deadline);
              deadline.remainingOrThrow();
              if (prompt == null || prompt.isBlank()) {
                return ReviewResult.rejected("Prompt must be present and non-empty");
              }
              if (prompt.length() > maxPromptCharacters) {
                return ReviewResult.rejected(
                    "Prompt exceeds the " + maxPromptCharacters + " character limit");
              }

              OpenAiGateway.ReviewResponse response;
              try (SiteOpenAiGovernor.Admission admission =
                  siteGovernor.admitReview(credential, accountId)) {
                try {
                  if (credential.shared()) {
                    String identifier =
                        safetyIdentifier
                            .forAccount(accountId)
                            .orElseThrow(
                                () ->
                                    new IllegalStateException(
                                        "site safety identifier is unavailable"));
                    response =
                        openAi.reviewWithUsageSingleAttempt(
                            credential.apiKey(),
                            model,
                            prompt,
                            identifier,
                            deadline.remainingOrThrow());
                  } else {
                    response =
                        new OpenAiGateway.ReviewResponse(
                            openAi.review(
                                credential.apiKey(), model, prompt, deadline.remainingOrThrow()),
                            OpenAiGateway.Usage.unknown());
                  }
                  admission.succeeded(response.usage());
                } catch (OpenAiException e) {
                  admission.failed(e);
                  throw e;
                }
              }
              logUsage(credential, model, response.usage());
              deadline.remainingOrThrow();
              return ReviewResult.success(response.text());
            });

    if (result.validationError() != null) {
      throw new ReviewValidationException(result.validationError());
    }
    return result.text();
  }

  int maxPromptCharacters() {
    return maxPromptCharacters;
  }

  int cachedModelAccountCount() {
    synchronized (modelCacheLock) {
      pruneExpiredLocked(clock.instant());
      return modelCache.size();
    }
  }

  private List<String> discoverAndCache(
      OpenAiCredentialProvider.Credential credential,
      OpenAiCredentialProvider.CacheIdentity cacheIdentity,
      String fingerprint,
      ReviewDeadline deadline)
      throws OpenAiBusyException, OpenAiException {
    if (!claimModelDiscovery(cacheIdentity)) {
      throw new OpenAiBusyException();
    }
    try {
      Optional<List<String>> completedByAnotherCall =
          cachedModels(cacheIdentity, fingerprint, clock.instant());
      if (completedByAnotherCall.isPresent()) {
        return completedByAnotherCall.get();
      }

      List<String> discovered;
      try (SiteOpenAiGovernor.Admission admission = siteGovernor.admitModelCall(credential)) {
        try {
          discovered =
              (credential.shared()
                      ? openAi.listModelsSingleAttempt(
                          credential.apiKey(), deadline.remainingOrThrow())
                      : openAi.listModels(credential.apiKey(), deadline.remainingOrThrow()))
                  .stream().filter(modelPolicy::allows).distinct().sorted().toList();
          admission.succeeded(null);
        } catch (OpenAiException e) {
          admission.failed(e);
          throw e;
        }
      }
      deadline.remainingOrThrow();
      cacheModels(cacheIdentity, fingerprint, discovered, clock.instant());
      return discovered;
    } finally {
      releaseModelDiscovery(cacheIdentity);
    }
  }

  private Optional<List<String>> cachedModels(
      OpenAiCredentialProvider.CacheIdentity cacheIdentity, String fingerprint, Instant now) {
    synchronized (modelCacheLock) {
      pruneExpiredLocked(now);
      CachedModels cached = modelCache.get(cacheIdentity);
      if (cached != null && cached.matches(fingerprint, now)) {
        return Optional.of(cached.models());
      }
      if (cached != null) {
        modelCache.remove(cacheIdentity);
      }
      return Optional.empty();
    }
  }

  private void cacheModels(
      OpenAiCredentialProvider.CacheIdentity cacheIdentity,
      String fingerprint,
      List<String> models,
      Instant now) {
    synchronized (modelCacheLock) {
      pruneExpiredLocked(now);
      modelCache.remove(cacheIdentity);
      while (modelCache.size() >= maxModelCacheEntries) {
        Iterator<OpenAiCredentialProvider.CacheIdentity> oldest = modelCache.keySet().iterator();
        if (!oldest.hasNext()) {
          break;
        }
        oldest.next();
        oldest.remove();
      }
      modelCache.put(cacheIdentity, new CachedModels(fingerprint, now.plus(modelCacheTtl), models));
    }
  }

  private void removeCachedModels(OpenAiCredentialProvider.CacheIdentity cacheIdentity) {
    synchronized (modelCacheLock) {
      modelCache.remove(cacheIdentity);
      pruneExpiredLocked(clock.instant());
    }
  }

  private boolean claimModelDiscovery(OpenAiCredentialProvider.CacheIdentity cacheIdentity) {
    synchronized (modelCacheLock) {
      return activeModelDiscoveries.add(cacheIdentity);
    }
  }

  private void releaseModelDiscovery(OpenAiCredentialProvider.CacheIdentity cacheIdentity) {
    synchronized (modelCacheLock) {
      activeModelDiscoveries.remove(cacheIdentity);
    }
  }

  private void pruneExpiredLocked(Instant now) {
    Iterator<CachedModels> entries = modelCache.values().iterator();
    while (entries.hasNext()) {
      if (!entries.next().isExpiredAt(now)) {
        break;
      }
      entries.remove();
    }
  }

  private static String credentialFingerprint(String apiKey) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(apiKey.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static void logUsage(
      OpenAiCredentialProvider.Credential credential, String model, OpenAiGateway.Usage usage) {
    if (!usage.known()) {
      return;
    }
    logger.atInfo().log(
        "OpenAI review usage source=%s model=%s inputTokens=%d cachedInputTokens=%d "
            + "outputTokens=%d reasoningTokens=%d totalTokens=%d",
        credential.source().wireName(),
        model,
        usage.inputTokens(),
        usage.cachedInputTokens(),
        usage.outputTokens(),
        usage.reasoningTokens(),
        usage.totalTokens());
  }
}
