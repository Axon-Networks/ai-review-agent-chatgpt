// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.annotations.PluginName;
import com.google.gerrit.server.config.PluginConfig;
import com.google.gerrit.server.config.PluginConfigFactory;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Immutable site policy loaded from the plugin section of {@code gerrit.config}. */
@Singleton
final class PluginSettings {
  enum CredentialMode {
    PER_USER("per_user"),
    SITE("site");

    private final String wireName;

    CredentialMode(String wireName) {
      this.wireName = wireName;
    }

    String wireName() {
      return wireName;
    }
  }

  static final int DEFAULT_SITE_REQUESTS_PER_HOUR = 100;
  static final int DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR = 10;
  static final long DEFAULT_SITE_TOKENS_PER_HOUR = 42_000_000L;
  static final long DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR = 4_200_000L;

  private final CredentialMode credentialMode;
  private final int siteMaxRequestsPerHour;
  private final int siteMaxRequestsPerUserPerHour;
  private final long siteMaxTokensPerHour;
  private final long siteMaxTokensPerUserPerHour;
  private final Set<String> siteAllowedProjects;

  @Inject
  PluginSettings(PluginConfigFactory configFactory, @PluginName String pluginName) {
    this(configFactory.getFromGerritConfig(pluginName, true));
  }

  private PluginSettings(PluginConfig config) {
    this(
        parseMode(config.getString("credentialMode")),
        config.getInt("siteMaxRequestsPerHour", DEFAULT_SITE_REQUESTS_PER_HOUR),
        config.getInt("siteMaxRequestsPerUserPerHour", DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR),
        config.getLong("siteMaxTokensPerHour", DEFAULT_SITE_TOKENS_PER_HOUR),
        config.getLong("siteMaxTokensPerUserPerHour", DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR),
        Arrays.stream(nullToEmpty(config.getStringList("siteAllowedProject")))
            .map(String::trim)
            .collect(Collectors.toUnmodifiableSet()));
  }

  PluginSettings(
      CredentialMode credentialMode,
      int siteMaxRequestsPerHour,
      int siteMaxRequestsPerUserPerHour,
      long siteMaxTokensPerHour,
      long siteMaxTokensPerUserPerHour) {
    this(
        credentialMode,
        siteMaxRequestsPerHour,
        siteMaxRequestsPerUserPerHour,
        siteMaxTokensPerHour,
        siteMaxTokensPerUserPerHour,
        Set.of());
  }

  PluginSettings(
      CredentialMode credentialMode,
      int siteMaxRequestsPerHour,
      int siteMaxRequestsPerUserPerHour,
      long siteMaxTokensPerHour,
      long siteMaxTokensPerUserPerHour,
      Set<String> siteAllowedProjects) {
    this.credentialMode = java.util.Objects.requireNonNull(credentialMode, "credentialMode");
    this.siteMaxRequestsPerHour = requirePositive(siteMaxRequestsPerHour, "siteMaxRequestsPerHour");
    this.siteMaxRequestsPerUserPerHour =
        requirePositive(siteMaxRequestsPerUserPerHour, "siteMaxRequestsPerUserPerHour");
    this.siteMaxTokensPerHour = requirePositive(siteMaxTokensPerHour, "siteMaxTokensPerHour");
    this.siteMaxTokensPerUserPerHour =
        requirePositive(siteMaxTokensPerUserPerHour, "siteMaxTokensPerUserPerHour");
    if (usesSiteCredential()
        && (this.siteMaxTokensPerHour < SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION
            || this.siteMaxTokensPerUserPerHour < SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION)) {
      throw new IllegalArgumentException(
          "site token quotas must cover one maximum-size review reservation");
    }
    Set<String> projects = Set.copyOf(siteAllowedProjects);
    if (projects.stream().anyMatch(String::isBlank)) {
      throw new IllegalArgumentException("siteAllowedProject must not be blank");
    }
    this.siteAllowedProjects = projects;
  }

  static PluginSettings perUserDefaults() {
    return new PluginSettings(
        CredentialMode.PER_USER,
        DEFAULT_SITE_REQUESTS_PER_HOUR,
        DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR,
        DEFAULT_SITE_TOKENS_PER_HOUR,
        DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR);
  }

  static PluginSettings siteDefaults() {
    return new PluginSettings(
        CredentialMode.SITE,
        DEFAULT_SITE_REQUESTS_PER_HOUR,
        DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR,
        DEFAULT_SITE_TOKENS_PER_HOUR,
        DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR);
  }

  CredentialMode credentialMode() {
    return credentialMode;
  }

  boolean usesSiteCredential() {
    return credentialMode == CredentialMode.SITE;
  }

  int siteMaxRequestsPerHour() {
    return siteMaxRequestsPerHour;
  }

  int siteMaxRequestsPerUserPerHour() {
    return siteMaxRequestsPerUserPerHour;
  }

  long siteMaxTokensPerHour() {
    return siteMaxTokensPerHour;
  }

  long siteMaxTokensPerUserPerHour() {
    return siteMaxTokensPerUserPerHour;
  }

  boolean allowsSiteProject(Project.NameKey project) {
    return !usesSiteCredential() || siteAllowedProjects.contains(project.get());
  }

  Set<String> siteAllowedProjects() {
    return siteAllowedProjects;
  }

  private static CredentialMode parseMode(String configured) {
    if (configured == null) {
      return CredentialMode.PER_USER;
    }
    String normalized = configured.trim().toLowerCase(Locale.ROOT);
    for (CredentialMode mode : CredentialMode.values()) {
      if (mode.wireName().equals(normalized)) {
        return mode;
      }
    }
    throw new IllegalArgumentException("credentialMode must be per_user or site");
  }

  private static String[] nullToEmpty(String[] values) {
    return values == null ? new String[0] : values;
  }

  private static int requirePositive(int value, String name) {
    if (value < 1) {
      throw new IllegalArgumentException(name + " must be positive");
    }
    return value;
  }

  private static long requirePositive(long value, String name) {
    if (value < 1) {
      throw new IllegalArgumentException(name + " must be positive");
    }
    return value;
  }
}
