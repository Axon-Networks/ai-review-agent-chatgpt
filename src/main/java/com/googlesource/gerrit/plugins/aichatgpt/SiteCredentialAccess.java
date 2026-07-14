// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.annotations.PluginName;
import com.google.gerrit.extensions.api.access.PluginPermission;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.permissions.PermissionBackend;
import com.google.gerrit.server.permissions.PermissionBackendException;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Objects;

/** Enforces explicit entitlement before an administrator-funded credential can be used. */
@Singleton
final class SiteCredentialAccess {
  static final String CAPABILITY = "useSiteOpenAiCredential";

  private final PluginSettings settings;
  private final PermissionBackend permissionBackend;
  private final PluginPermission permission;

  @Inject
  SiteCredentialAccess(
      PluginSettings settings, PermissionBackend permissionBackend, @PluginName String pluginName) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.permissionBackend = Objects.requireNonNull(permissionBackend, "permissionBackend");
    permission = new PluginPermission(pluginName, CAPABILITY, false);
  }

  void check(CurrentUser user) throws AuthException, PermissionBackendException {
    if (settings.usesSiteCredential()) {
      permissionBackend.user(user).check(permission);
    }
  }

  boolean isAllowed(CurrentUser user) {
    return !settings.usesSiteCredential() || permissionBackend.user(user).testOrFalse(permission);
  }

  void checkProject(Project.NameKey project) throws AuthException {
    if (settings.usesSiteCredential() && !settings.allowsSiteProject(project)) {
      throw new AuthException("Site-managed OpenAI access is not enabled for this project");
    }
  }
}
