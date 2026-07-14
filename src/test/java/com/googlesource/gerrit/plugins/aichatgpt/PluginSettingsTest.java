// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Project;
import com.google.gerrit.server.config.PluginConfig;
import com.google.gerrit.server.config.PluginConfigFactory;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class PluginSettingsTest {
  private static final String PLUGIN_NAME = "ai-review-agent-chatgpt";

  @Test
  void defaultsToBackwardCompatiblePerUserCredentialsAndConservativeSiteLimits() {
    PluginConfig config = Mockito.mock(PluginConfig.class);
    when(config.getInt("siteMaxRequestsPerHour", PluginSettings.DEFAULT_SITE_REQUESTS_PER_HOUR))
        .thenReturn(PluginSettings.DEFAULT_SITE_REQUESTS_PER_HOUR);
    when(config.getInt(
            "siteMaxRequestsPerUserPerHour",
            PluginSettings.DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR))
        .thenReturn(PluginSettings.DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR);
    when(config.getLong("siteMaxTokensPerHour", PluginSettings.DEFAULT_SITE_TOKENS_PER_HOUR))
        .thenReturn(PluginSettings.DEFAULT_SITE_TOKENS_PER_HOUR);
    when(config.getLong(
            "siteMaxTokensPerUserPerHour", PluginSettings.DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR))
        .thenReturn(PluginSettings.DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR);
    PluginSettings settings = settingsWith(config);

    assertEquals(PluginSettings.CredentialMode.PER_USER, settings.credentialMode());
    assertFalse(settings.usesSiteCredential());
    assertTrue(settings.siteMaxRequestsPerHour() > 0);
    assertTrue(settings.siteMaxRequestsPerUserPerHour() > 0);
    assertTrue(settings.siteMaxTokensPerHour() > 0);
    assertTrue(settings.siteMaxTokensPerUserPerHour() > 0);
  }

  @Test
  void readsExplicitSiteModeAndQuotaLimits() {
    PluginConfig config = Mockito.mock(PluginConfig.class);
    when(config.getString("credentialMode")).thenReturn("site");
    when(config.getInt("siteMaxRequestsPerHour", PluginSettings.DEFAULT_SITE_REQUESTS_PER_HOUR))
        .thenReturn(120);
    when(config.getInt(
            "siteMaxRequestsPerUserPerHour",
            PluginSettings.DEFAULT_SITE_REQUESTS_PER_USER_PER_HOUR))
        .thenReturn(12);
    when(config.getLong("siteMaxTokensPerHour", PluginSettings.DEFAULT_SITE_TOKENS_PER_HOUR))
        .thenReturn(1_000_000L);
    when(config.getLong(
            "siteMaxTokensPerUserPerHour", PluginSettings.DEFAULT_SITE_TOKENS_PER_USER_PER_HOUR))
        .thenReturn(500_000L);
    when(config.getStringList("siteAllowedProject"))
        .thenReturn(new String[] {" example/project ", "tools/project"});

    PluginSettings settings = settingsWith(config);

    assertEquals(PluginSettings.CredentialMode.SITE, settings.credentialMode());
    assertTrue(settings.usesSiteCredential());
    assertEquals(120, settings.siteMaxRequestsPerHour());
    assertEquals(12, settings.siteMaxRequestsPerUserPerHour());
    assertEquals(1_000_000L, settings.siteMaxTokensPerHour());
    assertEquals(500_000L, settings.siteMaxTokensPerUserPerHour());
    assertTrue(settings.allowsSiteProject(Project.nameKey("example/project")));
    assertFalse(settings.allowsSiteProject(Project.nameKey("unlisted/project")));
  }

  @Test
  void siteModeDeniesAllProjectsUntilAnAllowlistIsConfigured() {
    PluginSettings settings = PluginSettings.siteDefaults();

    assertFalse(settings.allowsSiteProject(Project.nameKey("example/project")));
  }

  @Test
  void rejectsUnknownModeAndNonPositiveLimits() {
    PluginConfig badMode = Mockito.mock(PluginConfig.class);
    when(badMode.getString("credentialMode")).thenReturn("hybrid");
    assertThrows(IllegalArgumentException.class, () -> settingsWith(badMode));

    assertThrows(
        IllegalArgumentException.class,
        () -> new PluginSettings(PluginSettings.CredentialMode.SITE, 0, 1, 1, 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new PluginSettings(
                PluginSettings.CredentialMode.SITE,
                100,
                10,
                SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION,
                SiteOpenAiGovernor.REVIEW_TOKEN_RESERVATION - 1));
  }

  private static PluginSettings settingsWith(PluginConfig config) {
    PluginConfigFactory factory = Mockito.mock(PluginConfigFactory.class);
    when(factory.getFromGerritConfig(PLUGIN_NAME, true)).thenReturn(config);
    return new PluginSettings(factory, PLUGIN_NAME);
  }
}
