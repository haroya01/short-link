package com.example.short_link.note.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.note.domain.RemotePoolRow;
import com.example.short_link.note.domain.repository.NoteFeedReader;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
class NoteRemotePoolPerAuthorIntegrationTest {

  private static final int PROLIFIC = 40;
  private static final int OTHERS = 10;

  @Autowired private NoteFeedReaderAdapter adapter;
  @Autowired private NoteFeedReader feeds;
  @Autowired private UserRepository users;
  @Autowired private EntityManager em;

  private final Instant until =
      Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MICROS);
  private final Instant since = until.minus(Duration.ofHours(72));
  private String tag;
  private Long viewer;
  private Long prolific;
  private Long steady;
  private final List<Long> prolificNotes = new ArrayList<>();
  private final List<Long> steadyNotes = new ArrayList<>();

  @BeforeEach
  void oneAccountPostsFarMoreThanTheRest() {
    tag = "p" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    viewer = user();
    for (int other = 0; other < OTHERS; other++) {
      Long account = account("o" + other);
      kept(account);
      if (other % 2 == 0) {
        kept(account);
      }
    }
    steady = account("steady");
    for (int i = 0; i < 5; i++) {
      steadyNotes.add(kept(steady));
    }
    prolific = account("prolific");
    for (int i = 0; i < PROLIFIC; i++) {
      prolificNotes.add(kept(prolific));
    }
  }

  private Long user() {
    UserEntity user = new UserEntity(tag + "@example.com", "google", tag);
    user.claimUsername(tag);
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

  private Long account(String name) {
    String uri = "https://pool-" + tag + ".example/users/" + name;
    exec(
        "INSERT INTO federation_remote_actor (actor_uri, key_id, public_key_pem, inbox, username,"
            + " domain, fetched_at, created_at, updated_at)"
            + " VALUES (?1, ?2, 'pem', ?3, ?4, ?5, NOW(6), NOW(6), NOW(6))",
        uri,
        uri + "#main-key",
        uri + "/inbox",
        name + tag,
        "pool-" + tag + ".example");
    return id("SELECT id FROM federation_remote_actor WHERE actor_uri = ?1", uri);
  }

  private Long kept(Long account) {
    String uri = "https://pool-" + tag + ".example/statuses/" + UUID.randomUUID();
    Instant at = until.minus(Duration.ofHours(1));
    exec(
        "INSERT INTO note (remote_actor_id, uri, body, created_at, visibility, language)"
            + " VALUES (?1, ?2, 'hi', ?3, 'PUBLIC', 'ko')",
        account,
        uri,
        at);
    Long note = id("SELECT id FROM note WHERE uri = ?1", uri);
    exec("INSERT INTO federation_relayed_note (note_id, received_at) VALUES (?1, ?2)", note, at);
    return note;
  }

  private void viewerFollows(Long account) {
    exec(
        "INSERT INTO federation_following (user_id, remote_actor_id, follow_activity_id,"
            + " accepted_at, created_at, updated_at) VALUES (?1, ?2, ?3, NOW(6), NOW(6), NOW(6))",
        viewer,
        account,
        "https://kurl.me/follow/" + tag + account);
  }

  private List<RemotePoolRow> pool(int limit, boolean withFollowed, int perAuthor) {
    return adapter.remotePool(viewer, since, until, limit, withFollowed, perAuthor);
  }

  private static List<Long> notesOf(List<RemotePoolRow> pool, Long account) {
    return pool.stream()
        .filter(row -> row.remoteActorId().equals(account))
        .map(RemotePoolRow::id)
        .toList();
  }

  private static long authors(List<RemotePoolRow> pool) {
    return pool.stream().map(RemotePoolRow::remoteActorId).distinct().count();
  }

  @Test
  void onlyAnAccountsNewestFewAreCandidatesSoTheNewestPoolHoldsMoreAccounts() {
    List<RemotePoolRow> capped = pool(20, false, 3);

    assertThat(notesOf(capped, prolific))
        .containsExactly(
            prolificNotes.get(PROLIFIC - 1),
            prolificNotes.get(PROLIFIC - 2),
            prolificNotes.get(PROLIFIC - 3));
    assertThat(notesOf(capped, steady))
        .containsExactly(steadyNotes.get(4), steadyNotes.get(3), steadyNotes.get(2));
    assertThat(authors(capped)).isEqualTo(OTHERS + 2);
    assertThat(capped).hasSize(20);
    assertThat(capped).extracting(RemotePoolRow::id).isSortedAccordingTo((a, b) -> b.compareTo(a));
  }

  @Test
  void withoutALimitPerAccountThePoolIsTheNewestNotesWhoeverWroteThem() {
    for (int none : new int[] {0, -1}) {
      List<RemotePoolRow> newest = pool(20, false, none);

      assertThat(newest)
          .extracting(RemotePoolRow::id)
          .containsExactlyElementsOf(prolificNotes.reversed().subList(0, 20));
      assertThat(authors(newest)).isEqualTo(1);
    }
  }

  @Test
  void anAccountTheReaderFollowsIsNotHeldToTheLimitInTheHomesPoolAndStaysOutOfTheOther() {
    viewerFollows(prolific);

    List<RemotePoolRow> home = pool(1_000, true, 3);
    assertThat(notesOf(home, prolific)).hasSize(PROLIFIC);
    assertThat(notesOf(home, steady)).hasSize(3);

    List<RemotePoolRow> elsewhere = pool(1_000, false, 3);
    assertThat(notesOf(elsewhere, prolific)).isEmpty();
    assertThat(notesOf(elsewhere, steady)).hasSize(3);

    List<RemotePoolRow> anonymous = adapter.remotePool(null, since, until, 1_000, true, 3);
    assertThat(notesOf(anonymous, prolific)).hasSize(3);
  }

  @Test
  void theLimitComesFromTheSettingWhenThePoolIsAskedForAsUsual() {
    List<RemotePoolRow> asked = feeds.remotePool(viewer, since, until, 1_000, false);

    assertThat(notesOf(asked, prolific)).hasSize(3);
    assertThat(notesOf(asked, steady)).hasSize(3);
  }
}
