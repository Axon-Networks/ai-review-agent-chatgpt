// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestReadView;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.permissions.PermissionBackendException;
import com.google.inject.Inject;
import com.google.inject.Singleton;

/** Lists models only after applying all authorization for the current change. */
@Singleton
public class GetChangeModels implements RestReadView<ChangeResource> {
  private final AiAccess access;
  private final GetModels models;

  @Inject
  public GetChangeModels(AiAccess access, GetModels models) {
    this.access = access;
    this.models = models;
  }

  @Override
  public Response<GetModels.Output> apply(ChangeResource resource)
      throws AuthException, ResourceConflictException, PermissionBackendException {
    Account.Id accountId = access.check(resource);
    return models.forAccount(accountId);
  }
}
