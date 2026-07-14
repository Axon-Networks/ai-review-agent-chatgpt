// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.extensions.common.DiffInfo;
import com.google.gerrit.extensions.common.FileInfo;
import com.google.gerrit.server.change.ChangeResource;
import java.util.Map;

/** Narrow, patch-set-pinned source used by {@link ChangePromptBuilder}. */
interface ChangeDiffSource {
  Revision open(ChangeResource resource, int patchSetNumber) throws Exception;

  interface Revision {
    Map<String, FileInfo> files() throws Exception;

    DiffInfo diff(String path) throws Exception;
  }
}
