// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

class ApiKeyNotConfiguredException extends Exception {
  private static final long serialVersionUID = 1L;

  ApiKeyNotConfiguredException() {
    super("OpenAI API key is not configured");
  }
}
