// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.extensions.restapi.RestApiModule;
import com.google.gerrit.server.account.AccountResource;
import com.google.gerrit.server.change.ChangeResource;

/** Gerrit REST bindings for the combined ChatGPT review-agent plugin. */
public final class Module extends RestApiModule {
  static final String CREDENTIALS_ENDPOINT = "credentials";
  static final String MODELS_ENDPOINT = "models";
  static final String REVIEW_ENDPOINT = "review";

  @Override
  protected void configure() {
    get(AccountResource.ACCOUNT_KIND, CREDENTIALS_ENDPOINT).to(GetCredentials.class);
    put(AccountResource.ACCOUNT_KIND, CREDENTIALS_ENDPOINT).to(PutCredentials.class);
    delete(AccountResource.ACCOUNT_KIND, CREDENTIALS_ENDPOINT).to(DeleteCredentials.class);
    get(AccountResource.ACCOUNT_KIND, MODELS_ENDPOINT).to(GetModels.class);
    post(ChangeResource.CHANGE_KIND, REVIEW_ENDPOINT).to(ReviewChange.class);
  }
}
