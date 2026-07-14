// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

/** API-key status DTO. The key itself is intentionally never represented. */
public class CredentialInfo {
  public final boolean configured;

  public CredentialInfo(boolean configured) {
    this.configured = configured;
  }
}
