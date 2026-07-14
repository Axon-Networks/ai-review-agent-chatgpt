// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.extensions.annotations.PluginName;
import com.google.gerrit.server.config.PluginConfigFactory;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Restricts discovery and requests to explicitly supported Responses API models. */
@Singleton
class ModelPolicy {
  static final int MAX_MODEL_ID_CHARACTERS = 256;
  static final Set<String> DEFAULT_ALLOWED_MODELS =
      Set.of(
          "gpt-5.6",
          "gpt-5.6-sol",
          "gpt-5.6-terra",
          "gpt-5.6-luna",
          "gpt-4.1",
          "gpt-4.1-mini",
          "gpt-4.1-nano",
          "gpt-4.1-2025-04-14",
          "gpt-4.1-mini-2025-04-14",
          "gpt-4.1-nano-2025-04-14");

  private final Set<String> allowedModels;

  @Inject
  ModelPolicy(PluginConfigFactory configFactory, @PluginName String pluginName) {
    this(
        Arrays.stream(configFactory.getFromGerritConfig(pluginName).getStringList("allowedModel"))
            .map(String::trim)
            .collect(Collectors.toUnmodifiableSet()));
  }

  ModelPolicy(Set<String> configuredAllowlist) {
    Set<String> requestedModels = Set.copyOf(configuredAllowlist);
    Set<String> unsupportedModels =
        requestedModels.stream()
            .filter(model -> !DEFAULT_ALLOWED_MODELS.contains(model))
            .collect(Collectors.toUnmodifiableSet());
    if (!unsupportedModels.isEmpty()) {
      throw new IllegalArgumentException(
          "allowedModel must be one of the built-in Responses-compatible model IDs; unsupported: "
              + unsupportedModels.stream().sorted().collect(Collectors.joining(", ")));
    }
    allowedModels = requestedModels.isEmpty() ? DEFAULT_ALLOWED_MODELS : requestedModels;
  }

  boolean allows(String model) {
    return model != null && allowedModels.contains(model);
  }
}
