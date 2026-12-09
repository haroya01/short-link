package com.example.short_link.note.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.common.note.NoteTopicReader;
import com.example.short_link.note.domain.NoteEntity;
import com.example.short_link.note.domain.RemotePoolRow;
import com.example.short_link.note.domain.repository.NoteFeedReader;
import com.example.short_link.note.domain.repository.NoteTrendsReader;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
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
class NoteThreadAnswersIntegrationTest {

  @Autowired private NoteFeedReader feeds;
  @Autowired private NoteTrendsReader trends;
  @Autowired private UserRepository users;
  @Autowired private EntityManager em;

  private final Instant at = Instant.now().minusSeconds(60);
  private String tag;
  private Long viewer;
  private Long member;
  private Long kept;
  private Long answer;
  private Long answerer;

  @BeforeEach
  void aKeptNoteWithAnAnswerBroughtInFromItsServer() {
    tag = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    viewer = user("v");
    member = user("m");
    kept = remoteNote(account("yui"), null);
    exec("INSERT INTO federation_relayed_note (note_id, received_at) VALUES (?1, ?2)", kept, at);
    answerer = account("aoi");
    answer = remoteNote(answerer, kept);
    exec(
        "INSERT INTO federation_relayed_note (note_id, thread_note_id, received_at)"
            + " VALUES (?1, ?2, ?3)",
        answer,
        kept,
        at);
    for (Long note : List.of(kept, answer)) {
      exec(
          "INSERT INTO note_like (note_id, user_id, created_at) VALUES (?1, ?2, NOW(6))",
          note,
          member);
      exec("INSERT INTO note_tag (note_id, tag) VALUES (?1, ?2)", note, tag);
    }
  }

  private Long user(String prefix) {
    String name = prefix + tag;
    UserEntity user = new UserEntity(name + "@example.com", "google", name);
    user.claimUsername(name);
    return users.save(user).getId();
  }

  private void exec(String sql, Object... values) {
    var query = em.createNativeQuery(sql);
    for (int i = 0; i < values.length; i++) {
      query.setParameter(i + 1, values[i]);
    }
    query.executeUpdate();
  }

  private Long id(String sql, Object... values) {
    var query = em.createNativeQuery(sql);
    for (int i = 0; i < values.length; i++) {
      query.setParameter(i + 1, values[i]);
    }
    return ((Number) query.getSingleResult()).longValue();
  }

  private String domain() {
    return "thread-" + tag + ".example";
  }

  private Long account(String name) {
    String uri = "https://" + domain() + "/users/" + name;
    exec(
        "INSERT INTO federation_remote_actor (actor_uri, key_id, public_key_pem, inbox, username,"
            + " domain, indexable, fetched_at, created_at, updated_at)"
            + " VALUES (?1, ?2, 'pem', ?3, ?4, ?5, TRUE, NOW(6), NOW(6), NOW(6))",
        uri,
        uri + "#main-key",
        uri + "/inbox",
        name + tag,
        domain());
    return id("SELECT id FROM federation_remote_actor WHERE actor_uri = ?1", uri);
  }

  private Long remoteNote(Long account, Long parent) {
    String uri = "https://" + domain() + "/users/u/statuses/" + UUID.randomUUID();
    exec(
        "INSERT INTO note (remote_actor_id, uri, body, created_at, visibility, language,"
            + " in_reply_to_id, reply) VALUES (?1, ?2, ?3, ?4, 'PUBLIC', 'ko', ?5, ?6)",
        account,
        uri,
        "about " + tag,
        at,
        parent,
        parent != null);
    return id("SELECT id FROM note WHERE uri = ?1", uri);
  }

  private String uriOf(Long noteId) {
    return (String)
        em.createNativeQuery("SELECT uri FROM note WHERE id = ?1")
            .setParameter(1, noteId)
            .getSingleResult();
  }

  private static List<Long> ids(List<NoteEntity> notes) {
    return notes.stream().map(NoteEntity::getId).toList();
  }

  private List<Long> answers(Long viewerId) {
    return ids(feeds.replies(kept, viewerId, 0L, 50));
  }

  @Test
  void theAnswerShowsUnderItsNoteAndInNoListOfNotesFromElsewhereOrSearch() {
    assertThat(answers(viewer)).containsExactly(answer);
    assertThat(answers(null)).containsExactly(answer);

    assertThat(ids(feeds.latestBefore(viewer, null, 500))).contains(kept).doesNotContain(answer);
    assertThat(ids(feeds.federatedBefore(viewer, null, 500))).contains(kept).doesNotContain(answer);
    assertThat(
            feeds
                .remotePool(viewer, at.minus(Duration.ofHours(1)), at.plusSeconds(120), 1_000, true)
                .stream()
                .map(RemotePoolRow::id))
        .contains(kept)
        .doesNotContain(answer);
    assertThat(ids(trends.trending(viewer, 0, 500))).contains(kept).doesNotContain(answer);
    assertThat(ids(feeds.search(null, "%" + tag + "%", viewer, 0, 50))).containsExactly(kept);
    assertThat(ids(feeds.tagged(tag, viewer, 0, 50))).containsExactly(kept);
    assertThat(feeds.taggedBefore(tag, viewer, null, 50))
        .extracting(NoteTopicReader.Kept::id)
        .containsExactly(kept);
    assertThat(feeds.taggedAmong(tag, viewer, List.of(uriOf(kept), uriOf(answer))))
        .containsExactly(uriOf(kept));
    assertThat(ids(feeds.search(null, "%" + tag + "%", null, 0, 50))).containsExactly(kept);
  }

  @Test
  void aReaderWhoBlockedOrMutedItsAuthorOrThatServerDoesNotSeeTheAnswer() {
    Long blocker = user("b");
    Long muter = user("u");
    Long walled = user("w");
    exec(
        "INSERT INTO federation_remote_block (user_id, remote_actor_id, created_at)"
            + " VALUES (?1, ?2, NOW(6))",
        blocker,
        answerer);
    exec(
        "INSERT INTO federation_remote_mute (user_id, remote_actor_id, hide_notifications,"
            + " expires_at, created_at) VALUES (?1, ?2, FALSE, NULL, NOW(6))",
        muter,
        answerer);
    exec(
        "INSERT INTO user_domain_block (user_id, domain, created_at) VALUES (?1, ?2, NOW(6))",
        walled,
        domain());

    assertThat(answers(blocker)).isEmpty();
    assertThat(answers(muter)).isEmpty();
    assertThat(answers(walled)).isEmpty();
    assertThat(answers(viewer)).containsExactly(answer);
  }

  @Test
  void anAnswerFromAServerModeratorsSuspendedIsShownToNoOne() {
    exec(
        "INSERT INTO federation_domain_block (domain, severity, created_at)"
            + " VALUES (?1, 'SUSPEND', NOW(6))",
        domain());

    assertThat(answers(viewer)).isEmpty();
    assertThat(answers(null)).isEmpty();
  }
}
