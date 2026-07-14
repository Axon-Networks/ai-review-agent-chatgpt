// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

/** Signals that Gerrit could not produce a patch-set-pinned review context. */
class ChangePromptBuildException extends Exception {
  private static final long serialVersionUID = 1L;

  ChangePromptBuildException(String message) {
    super(message);
  }

  ChangePromptBuildException(String message, Throwable cause) {
    super(message, cause);
  }
}
