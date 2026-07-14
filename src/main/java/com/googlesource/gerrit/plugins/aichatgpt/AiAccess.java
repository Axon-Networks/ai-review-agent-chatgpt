// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackendException;
import com.google.inject.Inject;
import com.google.inject.Singleton;

/** Enforces Gerrit's AI-review policy before any code can leave the server. */
@Singleton
class AiAccess {
  private final SiteCredentialAccess siteCredentialAccess;

  @Inject
  AiAccess(SiteCredentialAccess siteCredentialAccess) {
    this.siteCredentialAccess = siteCredentialAccess;
  }

  Account.Id check(ChangeResource resource)
      throws AuthException, ResourceConflictException, PermissionBackendException {
    CurrentUser user = resource.getUser();
    if (!user.isIdentifiedUser()) {
      throw new AuthException("Authentication required");
    }
    if (user.isImpersonating()) {
      throw new AuthException("Impersonated AI review is not allowed");
    }

    checkSiteCredential(user, resource.getProject());
    resource.permissions().check(ChangePermission.AI_REVIEW);
    if (resource.getChange().isPrivate()) {
      throw new ResourceConflictException("AI review is disabled for private changes");
    }
    return user.getAccountId();
  }

  void checkSiteCredential(CurrentUser user, Project.NameKey project)
      throws AuthException, PermissionBackendException {
    siteCredentialAccess.check(user);
    siteCredentialAccess.checkProject(project);
  }
}
