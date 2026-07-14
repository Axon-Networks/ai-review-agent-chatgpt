// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.api.access.PluginPermission;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.permissions.PermissionBackend;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SiteCredentialAccessTest {
  private static final String PLUGIN_NAME = "ai-review-agent-chatgpt";

  @Test
  void perUserModeNeedsNoSiteCapability() throws Exception {
    PermissionBackend backend = Mockito.mock(PermissionBackend.class);
    SiteCredentialAccess access =
        new SiteCredentialAccess(PluginSettings.perUserDefaults(), backend, PLUGIN_NAME);

    access.check(Mockito.mock(CurrentUser.class));

    verifyNoInteractions(backend);
  }

  @Test
  void siteModeChecksTheFailClosedPluginCapability() throws Exception {
    PermissionBackend backend = Mockito.mock(PermissionBackend.class);
    PermissionBackend.WithUser permissions = Mockito.mock(PermissionBackend.WithUser.class);
    CurrentUser user = Mockito.mock(CurrentUser.class);
    when(backend.user(user)).thenReturn(permissions);
    SiteCredentialAccess access =
        new SiteCredentialAccess(PluginSettings.siteDefaults(), backend, PLUGIN_NAME);

    access.check(user);

    verify(permissions)
        .check(
            argThat(
                permission ->
                    permission instanceof PluginPermission pluginPermission
                        && PLUGIN_NAME.equals(pluginPermission.pluginName())
                        && SiteCredentialAccess.CAPABILITY.equals(pluginPermission.capability())
                        && !pluginPermission.fallBackToAdmin()));
  }

  @Test
  void reportsWhetherSiteAccessIsAvailableWithoutThrowing() {
    PermissionBackend backend = Mockito.mock(PermissionBackend.class);
    PermissionBackend.WithUser permissions = Mockito.mock(PermissionBackend.WithUser.class);
    CurrentUser user = Mockito.mock(CurrentUser.class);
    when(backend.user(user)).thenReturn(permissions);
    when(permissions.testOrFalse(Mockito.any(PluginPermission.class))).thenReturn(true, false);
    SiteCredentialAccess access =
        new SiteCredentialAccess(PluginSettings.siteDefaults(), backend, PLUGIN_NAME);

    assertTrue(access.isAllowed(user));
    assertFalse(access.isAllowed(user));
  }

  @Test
  void siteModeRequiresAnExplicitlyAllowedProject() throws Exception {
    PermissionBackend backend = Mockito.mock(PermissionBackend.class);
    SiteCredentialAccess denyAll =
        new SiteCredentialAccess(PluginSettings.siteDefaults(), backend, PLUGIN_NAME);

    assertThrows(
        AuthException.class, () -> denyAll.checkProject(Project.nameKey("example/project")));

    PluginSettings allowedSettings =
        new PluginSettings(
            PluginSettings.CredentialMode.SITE,
            100,
            10,
            11_000_000,
            1_100_000,
            Set.of("example/project"));
    SiteCredentialAccess allowed = new SiteCredentialAccess(allowedSettings, backend, PLUGIN_NAME);

    allowed.checkProject(Project.nameKey("example/project"));
  }
}
