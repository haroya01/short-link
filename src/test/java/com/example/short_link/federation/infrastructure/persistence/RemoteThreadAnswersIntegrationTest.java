package com.example.short_link.federation.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.federation.domain.foryou.ReachTarget;
import com.example.short_link.federation.domain.repository.FederationRelayedNoteRepository;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository.Counts;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository.Postponed;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Tag("integration")
class RemoteThreadAnswersIntegrationTest {

  private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

  @Autowired private RemoteNoteReachRepository reach;
  @Autowired private FederationRelayedNoteRepository relayed;
  @Autowired private UserRepository users;
  @Autowired private JdbcTemplate jdbc;

  private String tag;
  private Long author;

  @BeforeEach
  void someoneElsewhere() {
    tag = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    String uri = "https://thread-" + tag + ".example/users/yui";
    jdbc.update(
        "INSERT INTO federation_remote_actor (actor_uri, key_id, public_key_pem, inbox,"
            + " username, domain, fetched_at, created_at, updated_at)"
            + " VALUES (?, ?, 'pem', ?, ?, ?, NOW(6), NOW(6), NOW(6))",
        uri,
        uri + "#main-key",
        uri + "/inbox",
        "yui" + tag,
        "thread-" + tag + ".example");
    author =
        jdbc.queryForObject(
            "SELECT id FROM federation_remote_actor WHERE actor_uri = ?", Long.class, uri);
  }

  private String uri(int status) {
    return "https://thread-" + tag + ".example/users/yui/statuses/" + status;
  }

  private Long note(int status, Long parent) {
    jdbc.update(
        "INSERT INTO note (remote_actor_id, uri, body, created_at, visibility, in_reply_to_id,"
            + " reply) VALUES (?, ?, 'hi', ?, 'PUBLIC', ?, ?)",
        author,
        uri(status),
        LocalDateTime.ofInstant(NOW.minus(Duration.ofHours(1)), ZoneOffset.UTC),
        parent,
        parent != null);
    return jdbc.queryForObject("SELECT id FROM note WHERE uri = ?", Long.class, uri(status));
  }

  private Long member() {
    UserEntity user = new UserEntity("m" + tag + "@example.com", "google", "m" + tag);
    user.claimUsername("m" + tag);
    return users.save(user).getId();
  }

  @Test
  void aKeptNoteIsAThreadToAskAboutOnlyWhileItsServerCountsMoreRepliesThanAreHere() {
    Long asked = note(100, null);
    Long unasked = note(101, null);
    Long gone = note(102, null);
    Long untracked = note(103, null);
    ReachTarget target = new ReachTarget("thread-" + tag + ".example", "100");
    reach.track(asked, target, new Counts(0, 0, 2), NOW, NOW.plus(Duration.ofHours(1)));
    reach.track(unasked, null, new Counts(0, 0, 2), NOW, NOW);
    reach.track(gone, target, new Counts(0, 0, 2), NOW, NOW);
    reach.postponed(List.of(new Postponed(gone, null, 0, NOW)));

    assertThat(reach.threadWithMoreReplies(asked))
        .contains(
            new RemoteNoteReachRepository.Thread(
                asked, "thread-" + tag + ".example", "100", uri(100)));
    assertThat(reach.threadWithMoreReplies(unasked)).isEmpty();
    assertThat(reach.threadWithMoreReplies(gone)).isEmpty();
    assertThat(reach.threadWithMoreReplies(untracked)).isEmpty();

    note(201, asked);
    assertThat(reach.threadWithMoreReplies(asked)).isPresent();
    note(202, asked);
    assertThat(reach.threadWithMoreReplies(asked)).isEmpty();
  }

  @Test
  void anAnswerIsListedUnderItsThreadAndCountsTowardNoRelaysOrPullsDay() {
    Instant since = NOW.minus(Duration.ofMinutes(1));
    Long thread = note(100, null);
    relayed.mark(thread, null, NOW);
    long relayedBefore = relayed.relayedSince(since);
    long pulledBefore = relayed.pulledSince(since);
    long trendedBefore = relayed.trendedSince(since);
    long unsubscribedBefore = relayed.countByRelay().getOrDefault(0L, 0L);
    Long first = note(201, thread);
    Long second = note(202, thread);

    relayed.markAnswer(second, thread, NOW);
    relayed.markAnswer(first, thread, NOW);

    assertThat(relayed.answersOf(thread)).containsExactly(first, second);
    assertThat(relayed.answersOf(first)).isEmpty();
    assertThat(relayed.relayedSince(since)).isEqualTo(relayedBefore);
    assertThat(relayed.pulledSince(since)).isEqualTo(pulledBefore);
    assertThat(relayed.trendedSince(since)).isEqualTo(trendedBefore);
    assertThat(relayed.countByRelay().getOrDefault(0L, 0L)).isEqualTo(unsubscribedBefore);
  }

  @Test
  void anAnswerNoMemberTouchedIsSweptAsAnyRelayedNoteAndALikedOneStays() {
    Long thread = note(100, null);
    Long untouched = note(201, thread);
    Long liked = note(202, thread);
    relayed.markAnswer(untouched, thread, NOW.minus(Duration.ofDays(8)));
    relayed.markAnswer(liked, thread, NOW.minus(Duration.ofDays(8)));
    jdbc.update(
        "INSERT INTO note_like (note_id, user_id, created_at) VALUES (?, ?, NOW(6))",
        liked,
        member());

    List<Long> expired = relayed.expired(NOW.minus(Duration.ofDays(7)), 1_000);

    assertThat(expired).contains(untouched).doesNotContain(liked);
    assertThat(relayed.deleteUntouched(List.of(untouched, liked))).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM note WHERE id IN (?, ?)", Long.class, untouched, liked))
        .isEqualTo(1);
    assertThat(relayed.answersOf(thread)).containsExactly(liked);
  }
}
