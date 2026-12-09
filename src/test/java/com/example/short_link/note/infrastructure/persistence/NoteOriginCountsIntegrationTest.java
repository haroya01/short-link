package com.example.short_link.note.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.common.note.NoteViewReader;
import com.example.short_link.note.application.read.NoteView;
import com.example.short_link.note.application.write.NoteInteractions;
import com.example.short_link.note.domain.NoteStats;
import com.example.short_link.note.domain.repository.NotePageReader;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Tag("integration")
class NoteOriginCountsIntegrationTest {

  private static final Instant COUNTED =
      Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS);
  private static final Instant BEFORE = COUNTED.minus(Duration.ofMinutes(10));
  private static final Instant AFTER = COUNTED.plus(Duration.ofMinutes(10));

  @Autowired private NotePageReader pages;
  @Autowired private NoteInteractions interactions;
  @Autowired private NoteViewReader views;
  @Autowired private UserRepository users;
  @Autowired private EntityManager em;

  private String tag;
  private Long author;
  private Long early;
  private Long late;

  @BeforeEach
  void peopleHereAndElsewhere() {
    tag = "o" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    early = user("e");
    late = user("l");
    String uri = "https://origin-" + tag + ".example/users/yui";
    update(
        "INSERT INTO federation_remote_actor (actor_uri, key_id, public_key_pem, inbox,"
            + " username, domain, fetched_at, created_at, updated_at)"
            + " VALUES (?1, ?2, 'pem', ?3, ?4, ?5, NOW(6), NOW(6), NOW(6))",
        uri,
        uri + "#main-key",
        uri + "/inbox",
        "yui" + tag,
        "origin-" + tag + ".example");
    author = number("SELECT id FROM federation_remote_actor WHERE actor_uri = ?1", uri);
  }

  private Long user(String prefix) {
    String name = prefix + tag;
    UserEntity user = new UserEntity(name + "@example.com", "google", name);
    user.claimUsername(name);
    return users.save(user).getId();
  }

  private void update(String sql, Object... values) {
    var query = em.createNativeQuery(sql);
    for (int i = 0; i < values.length; i++) {
      query.setParameter(i + 1, values[i]);
    }
    query.executeUpdate();
  }

  private Long number(String sql, Object... values) {
    var query = em.createNativeQuery(sql);
    for (int i = 0; i < values.length; i++) {
      query.setParameter(i + 1, values[i]);
    }
    return ((Number) query.getSingleResult()).longValue();
  }

  private Long noteFromElsewhere() {
    String uri = "https://origin-" + tag + ".example/users/yui/statuses/" + UUID.randomUUID();
    update(
        "INSERT INTO note (remote_actor_id, uri, body, created_at, visibility)"
            + " VALUES (?1, ?2, 'hi', ?3, 'PUBLIC')",
        author,
        uri,
        BEFORE.minus(Duration.ofHours(1)));
    return number("SELECT id FROM note WHERE uri = ?1", uri);
  }

  private void reported(Long noteId, int likes, int reposts, int replies, Instant countedAt) {
    update(
        "INSERT INTO remote_note_reach (note_id, likes, reposts, replies, counted_at)"
            + " VALUES (?1, ?2, ?3, ?4, ?5)",
        noteId,
        likes,
        reposts,
        replies,
        countedAt);
  }

  private void liked(Long noteId, Long userId, Instant at) {
    update(
        "INSERT INTO note_like (note_id, user_id, created_at) VALUES (?1, ?2, ?3)",
        noteId,
        userId,
        at);
  }

  private void reposted(Long noteId, Long userId, Instant at) {
    update(
        "INSERT INTO note_repost (note_id, user_id, created_at) VALUES (?1, ?2, ?3)",
        noteId,
        userId,
        at);
  }

  private void answered(Long noteId, Long userId, Instant at, boolean hidden) {
    update(
        "INSERT INTO note (user_id, body, created_at, in_reply_to_id, reply_hidden_at)"
            + " VALUES (?1, 're', ?2, ?3, ?4)",
        userId,
        at,
        noteId,
        hidden ? at : null);
  }

  private void everyoneReacted(Long noteId) {
    liked(noteId, early, BEFORE);
    liked(noteId, late, AFTER);
    reposted(noteId, early, BEFORE);
    reposted(noteId, late, AFTER);
    answered(noteId, early, BEFORE, false);
    answered(noteId, late, AFTER, false);
    answered(noteId, late, AFTER, true);
  }

  private NoteStats stats(Long noteId) {
    return pages.stats(List.of(noteId)).getOrDefault(noteId, NoteStats.NONE);
  }

  @Test
  void aNoteFromElsewhereCountsWhatItsServerReportedAndWhatHappenedHereSince() {
    Long note = noteFromElsewhere();
    Long quiet = noteFromElsewhere();
    reported(note, 344, 234, 18, COUNTED);
    reported(quiet, 7, 1, 2, COUNTED);
    everyoneReacted(note);

    assertThat(pages.stats(List.of(note, quiet)))
        .containsEntry(note, new NoteStats(19, 345, 235, 0))
        .containsEntry(quiet, new NoteStats(2, 7, 1, 0));
  }

  @Test
  void aLikeRaisesTheCountByOneWhereverTheNoteIsShownAndTakingItBackLowersItAgain() {
    Long note = noteFromElsewhere();
    reported(note, 344, 234, 18, COUNTED);

    assertThat(interactions.setLike(late, note, true).likeCount()).isEqualTo(345);
    NoteView shown = (NoteView) views.view(note, late).orElseThrow();
    assertThat(shown.likeCount()).isEqualTo(345);
    assertThat(shown.likedByMe()).isTrue();
    assertThat(shown.repostCount()).isEqualTo(234);
    assertThat(shown.replyCount()).isEqualTo(18);
    assertThat(views.listed(late, List.of(note)).getFirst().view()).isEqualTo(shown);

    assertThat(interactions.setRepost(late, note, true).repostCount()).isEqualTo(235);
    assertThat(interactions.setLike(late, note, false).likeCount()).isEqualTo(344);
  }

  @Test
  void aNoteItsServerNoLongerShowsOrNeverCountedCountsOnlyWhatIsHere() {
    Long gone = noteFromElsewhere();
    Long uncounted = noteFromElsewhere();
    Long untracked = noteFromElsewhere();
    reported(gone, 344, 234, 18, COUNTED);
    update("UPDATE remote_note_reach SET gone_at = ?2 WHERE note_id = ?1", gone, AFTER);
    reported(uncounted, 344, 234, 18, null);
    for (Long note : List.of(gone, uncounted, untracked)) {
      everyoneReacted(note);
    }

    NoteStats here = new NoteStats(2, 2, 2, 0);
    assertThat(pages.stats(List.of(gone, uncounted, untracked)))
        .containsEntry(gone, here)
        .containsEntry(uncounted, here)
        .containsEntry(untracked, here);
  }

  @Test
  void theCountIsNeverLessThanWhatIsHere() {
    Long note = noteFromElsewhere();
    reported(note, 0, 0, 0, COUNTED);
    liked(note, early, BEFORE);
    liked(note, late, BEFORE);
    reposted(note, early, BEFORE);
    answered(note, early, BEFORE, false);

    assertThat(stats(note)).isEqualTo(new NoteStats(1, 2, 1, 0));
  }
}
