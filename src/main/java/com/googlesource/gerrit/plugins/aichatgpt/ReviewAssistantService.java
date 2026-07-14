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

  private final ApiKeyStore keyStore;
  private final OpenAiGateway openAi;
  private final ModelPolicy modelPolicy;
  private final OpenAiCallLimiter limiter;
  private final Clock clock;
  private final Duration modelCacheTtl;
  private final int maxPromptCharacters;
  private final int maxModelCacheEntries;
  private final Object modelCacheLock = new Object();
  // Insertion order is expiry order because all entries use the same expire-after-write TTL.
  private final Map<Account.Id, CachedModels> modelCache = new LinkedHashMap<>();

  @Inject
  ReviewAssistantService(
      ApiKeyStore keyStore,
      OpenAiClient openAi,
      ModelPolicy modelPolicy,
      OpenAiCallLimiter limiter) {
    this(
        keyStore,
        openAi,
        modelPolicy,
        limiter,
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
    if (modelCacheTtl == null || modelCacheTtl.isNegative() || modelCacheTtl.isZero()) {
      throw new IllegalArgumentException("modelCacheTtl must be positive");
    }
    if (maxPromptCharacters < 1) {
      throw new IllegalArgumentException("maxPromptCharacters must be positive");
    }
    if (maxModelCacheEntries < 1) {
      throw new IllegalArgumentException("maxModelCacheEntries must be positive");
    }
    this.keyStore = Objects.requireNonNull(keyStore);
    this.openAi = Objects.requireNonNull(openAi);
    this.modelPolicy = Objects.requireNonNull(modelPolicy);
    this.limiter = Objects.requireNonNull(limiter);
    this.clock = Objects.requireNonNull(clock);
    this.modelCacheTtl = modelCacheTtl;
    this.maxPromptCharacters = maxPromptCharacters;
    this.maxModelCacheEntries = maxModelCacheEntries;
  }

  Models models(Account.Id accountId) throws OpenAiBusyException, OpenAiException {
    Optional<String> apiKey = keyStore.get(accountId);
    if (apiKey.isEmpty()) {
      removeCachedModels(accountId);
      return new Models(false, List.of());
    }

    String key = apiKey.get();
    String fingerprint = credentialFingerprint(key);
    Optional<List<String>> cached = cachedModels(accountId, fingerprint, clock.instant());
    if (cached.isPresent()) {
      return new Models(true, cached.get());
    }

    ReviewDeadline deadline =
        ReviewDeadline.start(OpenAiGateway.DEFAULT_OPERATION_BUDGET);
    List<String> discovered =
        limiter.execute(
            accountId,
            () -> {
              Optional<List<String>> afterAdmission =
                  cachedModels(accountId, fingerprint, clock.instant());
              return afterAdmission.isPresent()
                  ? afterAdmission.get()
                  : discoverAndCache(accountId, key, fingerprint, deadline);
            });
    return new Models(true, discovered);
  }

  String review(
      Account.Id accountId,
      String model,
      ReviewDeadline deadline,
      PromptSupplier promptSupplier)
      throws ApiKeyNotConfiguredException,
          OpenAiBusyException,
          OpenAiException,
          ReviewValidationException {
    Objects.requireNonNull(deadline, "deadline");
    Objects.requireNonNull(promptSupplier, "promptSupplier");
    if (!modelPolicy.allows(model)) {
      throw new ReviewValidationException("Unsupported OpenAI model");
    }

    String apiKey = keyStore.get(accountId).orElseThrow(ApiKeyNotConfiguredException::new);
    String fingerprint = credentialFingerprint(apiKey);
    deadline.remainingOrThrow();

    ReviewResult result =
        limiter.execute(
            accountId,
            () -> {
              Optional<List<String>> cached =
                  cachedModels(accountId, fingerprint, clock.instant());
              List<String> discovered =
                  cached.isPresent()
                      ? cached.get()
                      : discoverAndCache(accountId, apiKey, fingerprint, deadline);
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

              String text =
                  openAi.review(apiKey, model, prompt, deadline.remainingOrThrow());
              deadline.remainingOrThrow();
              return ReviewResult.success(text);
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
      Account.Id accountId,
      String apiKey,
      String fingerprint,
      ReviewDeadline deadline)
      throws OpenAiException {
    List<String> discovered =
        openAi.listModels(apiKey, deadline.remainingOrThrow()).stream()
            .filter(modelPolicy::allows)
            .distinct()
            .sorted()
            .toList();
    deadline.remainingOrThrow();
    cacheModels(accountId, fingerprint, discovered, clock.instant());
    return discovered;
  }

  private Optional<List<String>> cachedModels(
      Account.Id accountId, String fingerprint, Instant now) {
    synchronized (modelCacheLock) {
      pruneExpiredLocked(now);
      CachedModels cached = modelCache.get(accountId);
      if (cached != null && cached.matches(fingerprint, now)) {
        return Optional.of(cached.models());
      }
      if (cached != null) {
        modelCache.remove(accountId);
      }
      return Optional.empty();
    }
  }

  private void cacheModels(
      Account.Id accountId, String fingerprint, List<String> models, Instant now) {
    synchronized (modelCacheLock) {
      pruneExpiredLocked(now);
      modelCache.remove(accountId);
      while (modelCache.size() >= maxModelCacheEntries) {
        Iterator<Account.Id> oldest = modelCache.keySet().iterator();
        if (!oldest.hasNext()) {
          break;
        }
        oldest.next();
        oldest.remove();
      }
      modelCache.put(
          accountId,
          new CachedModels(fingerprint, now.plus(modelCacheTtl), models));
    }
  }

  private void removeCachedModels(Account.Id accountId) {
    synchronized (modelCacheLock) {
      modelCache.remove(accountId);
      pruneExpiredLocked(clock.instant());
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
          MessageDigest.getInstance("SHA-256")
              .digest(apiKey.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }
}
