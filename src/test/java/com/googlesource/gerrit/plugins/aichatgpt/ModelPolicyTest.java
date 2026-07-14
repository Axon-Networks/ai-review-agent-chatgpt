// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.google.gerrit.server.config.PluginConfig;
import com.google.gerrit.server.config.PluginConfigFactory;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ModelPolicyTest {
  @Test
  void defaultPolicyAllowsOnlyDocumentedResponsesModels() {
    ModelPolicy policy = new ModelPolicy(Set.of());

    assertTrue(policy.allows("gpt-5.6"));
    assertTrue(policy.allows("gpt-5.6-sol"));
    assertTrue(policy.allows("gpt-5.6-terra"));
    assertTrue(policy.allows("gpt-5.6-luna"));
    assertTrue(policy.allows("gpt-4.1"));
    assertTrue(policy.allows("gpt-4.1-mini"));
    assertTrue(policy.allows("gpt-4.1-nano"));
    assertTrue(policy.allows("gpt-4.1-2025-04-14"));
    assertTrue(policy.allows("gpt-4.1-mini-2025-04-14"));
    assertTrue(policy.allows("gpt-4.1-nano-2025-04-14"));
    assertFalse(policy.allows("gpt-5.7"));
    assertFalse(policy.allows("gpt-5.6-mini"));
    assertFalse(policy.allows("gpt-4o"));
    assertFalse(policy.allows("gpt-4o-audio-preview"));
    assertFalse(policy.allows("gpt-image-1"));
    assertFalse(policy.allows("o3"));
    assertFalse(policy.allows(null));
  }

  @Test
  void configuredAllowlistFurtherRestrictsCompatibleModels() {
    ModelPolicy policy = new ModelPolicy(Set.of("gpt-5.6"));

    assertTrue(policy.allows("gpt-5.6"));
    assertFalse(policy.allows("gpt-4.1"));
  }

  @Test
  void readsRepeatedAllowedModelValuesFromGerritPluginConfiguration() {
    PluginConfigFactory factory = Mockito.mock(PluginConfigFactory.class);
    PluginConfig config = Mockito.mock(PluginConfig.class);
    when(factory.getFromGerritConfig("ai-review-agent-chatgpt")).thenReturn(config);
    when(config.getStringList("allowedModel"))
        .thenReturn(new String[] {" gpt-5.6 ", "gpt-4.1"});

    ModelPolicy policy = new ModelPolicy(factory, "ai-review-agent-chatgpt");

    assertTrue(policy.allows("gpt-5.6"));
    assertTrue(policy.allows("gpt-4.1"));
    assertFalse(policy.allows("gpt-5.6-mini"));
  }

  @Test
  void rejectsConfiguredModelOutsideBuiltInAllowlist() {
    assertThrows(IllegalArgumentException.class, () -> new ModelPolicy(Set.of("gpt-5.7")));
    assertThrows(IllegalArgumentException.class, () -> new ModelPolicy(Set.of("gpt-5.6-mini")));
    assertThrows(IllegalArgumentException.class, () -> new ModelPolicy(Set.of("gpt-image-1")));
  }

  @Test
  void rejectsBlankConfiguredModelInsteadOfSilentlyIgnoringIt() {
    PluginConfigFactory factory = Mockito.mock(PluginConfigFactory.class);
    PluginConfig config = Mockito.mock(PluginConfig.class);
    when(factory.getFromGerritConfig("ai-review-agent-chatgpt")).thenReturn(config);
    when(config.getStringList("allowedModel")).thenReturn(new String[] {" "});

    assertThrows(
        IllegalArgumentException.class,
        () -> new ModelPolicy(factory, "ai-review-agent-chatgpt"));
  }
}
