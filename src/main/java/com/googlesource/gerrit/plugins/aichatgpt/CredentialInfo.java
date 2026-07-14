// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

/** API-key status DTO. The key itself is intentionally never represented. */
public class CredentialInfo {
  public final boolean configured;
  public final String credentialMode;
  public final String credentialSource;
  public final boolean userCredentialsAllowed;
  public final boolean authorized;

  public CredentialInfo(boolean configured) {
    this(configured, "per_user", configured ? "per_user" : "none", true, true);
  }

  CredentialInfo(
      boolean configured,
      String credentialMode,
      String credentialSource,
      boolean userCredentialsAllowed,
      boolean authorized) {
    this.configured = configured;
    this.credentialMode = credentialMode;
    this.credentialSource = credentialSource;
    this.userCredentialsAllowed = userCredentialsAllowed;
    this.authorized = authorized;
  }

  @Override
  public String toString() {
    return "CredentialInfo[configured="
        + configured
        + ", credentialMode="
        + credentialMode
        + ", credentialSource="
        + credentialSource
        + ", userCredentialsAllowed="
        + userCredentialsAllowed
        + ", authorized="
        + authorized
        + "]";
  }
}
