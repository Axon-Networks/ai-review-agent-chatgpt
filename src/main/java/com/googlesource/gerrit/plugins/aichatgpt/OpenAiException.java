// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

/** A safe, user-facing representation of an upstream OpenAI failure. */
public class OpenAiException extends Exception {
  private static final long serialVersionUID = 1L;

  private final int statusCode;

  OpenAiException(int statusCode, String message) {
    super(message);
    this.statusCode = statusCode;
  }

  OpenAiException(int statusCode, String message, Throwable cause) {
    super(message, cause);
    this.statusCode = statusCode;
  }

  public int statusCode() {
    return statusCode;
  }
}
