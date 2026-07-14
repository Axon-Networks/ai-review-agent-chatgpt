// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Produces stable, non-identifying OpenAI safety identifiers using a separate site secret. */
@Singleton
final class SafetyIdentifier {
  private static final String ALGORITHM = "HmacSHA256";
  private static final String DOMAIN = "ai-review-safety-id:v1:";

  private final byte[] key;

  @Inject
  SafetyIdentifier(ApiKeyStore keyStore, PluginSettings settings) {
    if (!settings.usesSiteCredential()) {
      key = null;
      return;
    }
    Optional<byte[]> configured = keyStore.getSafetyIdentifierKey();
    if (configured.isEmpty()) {
      throw new IllegalStateException(
          "site credential mode requires a valid safetyIdentifierKey in SecureStore");
    }
    key = configured.orElseThrow().clone();
  }

  Optional<String> forAccount(Account.Id accountId) {
    Objects.requireNonNull(accountId, "accountId");
    if (key == null) {
      return Optional.empty();
    }
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(key, ALGORITHM));
      byte[] digest = mac.doFinal((DOMAIN + accountId.get()).getBytes(StandardCharsets.US_ASCII));
      return Optional.of(Base64.getUrlEncoder().withoutPadding().encodeToString(digest));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA-256 is unavailable", e);
    }
  }
}
