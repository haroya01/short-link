package com.example.short_link.note.application.read;

import com.example.short_link.note.domain.NoteAuthor;
import java.util.List;

public final class NoteViewFixtures {

  private NoteViewFixtures() {}

  public static NoteView note(
      Long id, String body, NoteAuthor author, Long inReplyToId, Long likeCount) {
    return new NoteView(
        id,
        body,
        null,
        null,
        likeCount,
        null,
        author,
        List.of(),
        null,
        inReplyToId,
        0,
        null,
        null,
        null,
        null,
        null,
        0,
        null,
        List.of(),
        null,
        false,
        false,
        "public",
        null,
        null,
        null,
        null,
        "everyone",
        null,
        false,
        null,
        null,
        List.of());
  }

  public static NoteView fromElsewhere(Long id) {
    return new NoteView(
        id,
        "hi",
        null,
        null,
        0L,
        null,
        null,
        List.of(),
        null,
        null,
        0,
        null,
        null,
        null,
        null,
        null,
        0,
        null,
        List.of(),
        null,
        false,
        false,
        "public",
        null,
        null,
        null,
        null,
        "everyone",
        null,
        false,
        new NoteView.Remote("NOTE", null, "https://elsewhere.example/@yui/1", null),
        null,
        List.of());
  }
}
