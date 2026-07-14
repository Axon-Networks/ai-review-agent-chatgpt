// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gerrit.extensions.annotations.Export;
import com.google.gerrit.extensions.config.CapabilityDefinition;
import com.google.inject.Binding;
import com.google.inject.spi.Elements;
import com.google.inject.spi.InstanceBinding;
import org.junit.jupiter.api.Test;

class ModuleTest {
  @Test
  void exportsTheSiteCredentialCapabilityUnderItsStableName() {
    CapabilityDefinition definition =
        Elements.getElements(new Module()).stream()
            .filter(Binding.class::isInstance)
            .map(Binding.class::cast)
            .filter(
                binding ->
                    binding.getKey().getTypeLiteral().getRawType() == CapabilityDefinition.class)
            .filter(
                binding -> {
                  java.lang.annotation.Annotation annotation = binding.getKey().getAnnotation();
                  return annotation instanceof Export export
                      && SiteCredentialAccess.CAPABILITY.equals(export.value());
                })
            .map(InstanceBinding.class::cast)
            .map(binding -> (CapabilityDefinition) binding.getInstance())
            .findFirst()
            .orElseThrow();

    assertEquals("Use site OpenAI credential", definition.getDescription());
  }
}
