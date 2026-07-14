// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static com.google.gerrit.extensions.client.DiffPreferencesInfo.Whitespace.IGNORE_NONE;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.Changes;
import com.google.gerrit.extensions.api.changes.FileApi;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.common.DiffInfo;
import com.google.gerrit.extensions.common.FileInfo;
import com.google.gerrit.server.change.ChangeResource;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class GerritChangeDiffSourceTest {
  @Test
  void pinsFilesAndDiffsToExplicitPatchSetAndPreservesWhitespace() throws Exception {
    GerritApi gerritApi = Mockito.mock(GerritApi.class);
    Changes changes = Mockito.mock(Changes.class);
    ChangeApi changeApi = Mockito.mock(ChangeApi.class);
    RevisionApi revisionApi = Mockito.mock(RevisionApi.class);
    FileApi fileApi = Mockito.mock(FileApi.class);
    FileApi.DiffRequest diffRequest = Mockito.mock(FileApi.DiffRequest.class);
    ChangeResource resource = Mockito.mock(ChangeResource.class);
    Map<String, FileInfo> files = Map.of("src/Main.java", new FileInfo());
    DiffInfo diff = new DiffInfo();

    when(resource.getProject()).thenReturn(Project.nameKey("test/project"));
    when(resource.getId()).thenReturn(Change.id(123));
    when(gerritApi.changes()).thenReturn(changes);
    when(changes.id("test/project", 123)).thenReturn(changeApi);
    when(changeApi.revision(7)).thenReturn(revisionApi);
    when(revisionApi.files()).thenReturn(files);
    when(revisionApi.file("src/Main.java")).thenReturn(fileApi);
    when(fileApi.diffRequest()).thenReturn(diffRequest);
    when(diffRequest.withWhitespace(IGNORE_NONE)).thenReturn(diffRequest);
    when(diffRequest.get()).thenReturn(diff);

    ChangeDiffSource.Revision revision = new GerritChangeDiffSource(gerritApi).open(resource, 7);

    assertSame(files, revision.files());
    assertSame(diff, revision.diff("src/Main.java"));
    verify(changeApi).revision(7);
    verify(diffRequest).withWhitespace(IGNORE_NONE);
  }
}
