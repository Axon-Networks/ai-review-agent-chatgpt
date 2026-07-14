// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

/** Fixed, user-safe failure raised while preparing or revalidating Gerrit context. */
final class ReviewContextException extends OpenAiException {
  private static final long serialVersionUID = 1L;

  ReviewContextException(String message) {
    super(409, message);
  }

  ReviewContextException(String message, Throwable cause) {
    super(409, message, cause);
  }
}
