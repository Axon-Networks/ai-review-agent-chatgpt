// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static com.google.gerrit.extensions.client.DiffPreferencesInfo.Whitespace.IGNORE_NONE;

import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.common.DiffInfo;
import com.google.gerrit.extensions.common.FileInfo;
import com.google.gerrit.server.change.ChangeResource;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Map;

/** Reads one explicitly numbered patch set through Gerrit's Java extension API. */
@Singleton
class GerritChangeDiffSource implements ChangeDiffSource {
  private final GerritApi gerritApi;

  @Inject
  GerritChangeDiffSource(GerritApi gerritApi) {
    this.gerritApi = gerritApi;
  }

  @Override
  public Revision open(ChangeResource resource, int patchSetNumber) throws Exception {
    RevisionApi revision =
        gerritApi
            .changes()
            .id(resource.getProject().get(), resource.getId().get())
            .revision(patchSetNumber);
    return new GerritRevision(revision);
  }

  private static final class GerritRevision implements Revision {
    private final RevisionApi revision;

    private GerritRevision(RevisionApi revision) {
      this.revision = revision;
    }

    @Override
    public Map<String, FileInfo> files() throws Exception {
      return revision.files();
    }

    @Override
    public DiffInfo diff(String path) throws Exception {
      return revision.file(path).diffRequest().withWhitespace(IGNORE_NONE).get();
    }
  }
}
