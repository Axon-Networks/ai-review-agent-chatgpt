// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

/** Indicates that the bounded OpenAI call capacity is already in use. */
class OpenAiBusyException extends Exception {
  private static final long serialVersionUID = 1L;

  OpenAiBusyException() {
    super("AI review capacity is busy; try again shortly");
  }

  OpenAiBusyException(String message) {
    super(message);
  }
}
