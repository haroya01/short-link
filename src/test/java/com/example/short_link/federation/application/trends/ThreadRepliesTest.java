package com.example.short_link.federation.application.trends;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.common.note.RemoteNotes;
import com.example.short_link.federation.application.ActivityStreams;
import com.example.short_link.federation.application.FederationProperties;
import com.example.short_link.federation.application.FederationUrls;
import com.example.short_link.federation.application.RemoteActorResolver;
import com.example.short_link.federation.application.RemoteNoteIntake;
import com.example.short_link.federation.application.RemoteNoteParser;
import com.example.short_link.federation.domain.RemoteActorDocument;
import com.example.short_link.federation.domain.RemoteActorEntity;
import com.example.short_link.federation.domain.repository.FederationRelayedNoteRepository;
import com.example.short_link.federation.domain.repository.RemoteActorRepository;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.StringJoiner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@ExtendWith(MockitoExtension.class)
class ThreadRepliesTest {

  private static final Instant NOW = Instant.parse("2026-12-09T03:00:00.123456789Z");
  private static final Instant KEPT_AT = Instant.parse("2026-12-09T03:00:00.123456Z");
  private static final String ORIGIN = "thread.example";
  private static final String ELSEWHERE = "elsewhere.example";
  private static final String ASKED = "https://thread.example/users/yui/statuses/100";
  private static final RemoteNoteReachRepository.Thread THREAD =
      new RemoteNoteReachRepository.Thread(7L, ORIGIN, "100", ASKED);
  private static final FederationUrls URLS =
      new FederationUrls(new FederationProperties("https://kurl.me", "https://blog.kurl.me"));
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Mock private FederationRelayedNoteRepository relayed;
  @Mock private RemoteNotes remoteNotes;
  @Mock private RemoteNoteIntake intake;
  @Mock private RemoteActorRepository actors;
  @Mock private RemoteActorResolver resolver;
  @Mock private ReplyConfirmation confirmation;
  @Mock private PlatformTransactionManager transactions;

  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

  @BeforeEach
  void theAskedNoteIsHereAndItsRepliersAreKnown() {
    lenient().when(remoteNotes.exists(ASKED)).thenReturn(true);
    lenient()
        .when(actors.findByActorUri(anyString()))
        .thenAnswer(
            asked -> {
              String actorUri = asked.getArgument(0);
              return Optional.of(actor(actorUri, URI.create(actorUri).getHost()));
            });
  }

  private ThreadReplies replies(int perThread, int authorsPerDay) {
    RepliesProperties props =
        new RepliesProperties(true, 0, perThread, authorsPerDay, 0, null, Duration.ZERO, null, 0);
    return new ThreadReplies(
        props,
        new RepliesBudget(props, clock),
        relayed,
        remoteNotes,
        intake,
        actors,
        resolver,
        confirmation,
        new TrendingStatusReader(new RemoteNoteParser(URLS), JSON),
        URLS,
        new TransactionTemplate(transactions),
        JSON,
        clock);
  }

  private ThreadReplies replies() {
    return replies(0, 0);
  }

  private static RemoteActorEntity actor(String actorUri, String domain) {
    return actor(actorUri, domain, false);
  }

  private static RemoteActorEntity actor(String actorUri, String domain, boolean noBot) {
    return new RemoteActorEntity(
        new RemoteActorDocument(
            actorUri,
            actorUri + "#main-key",
            "pem",
            actorUri + "/inbox",
            null,
            "someone",
            domain,
            null,
            null,
            null,
            true,
            true,
            List.of(),
            noBot),
        NOW);
  }

  private static ReplyConfirmation.Confirmed confirmed(String uri, String actorUri, String parent) {
    JsonNode note =
        JSON.readTree(
            """
            {"id":"%s","type":"Note","attributedTo":"%s","to":["%s"],"inReplyTo":"%s",
             "content":"<p>from its own server</p>","published":"2026-12-08T10:22:00Z"}"""
                .formatted(uri, actorUri, ActivityStreams.PUBLIC, parent));
    return new ReplyConfirmation.Confirmed(new RemoteNoteParser(URLS).parse(note, note), actorUri);
  }

  private static String uri(String host, String user, int id) {
    return "https://" + host + "/users/" + user + "/statuses/" + id;
  }

  private static ObjectNode reply(int id, int parent, String host, String user) {
    return (ObjectNode)
        JSON.readTree(
            """
            {"id":"%1$d","uri":"https://%3$s/users/%4$s/statuses/%1$d",
             "url":"https://%3$s/@%4$s/%1$d","created_at":"2026-12-08T10:%5$02d:00.000Z",
             "in_reply_to_id":"%2$d","visibility":"public","sensitive":false,"spoiler_text":"",
             "language":"ko","content":"<p>reply %1$d</p>","reblog":null,
             "media_attachments":[],"mentions":[],"emojis":[],"card":null,"poll":null,
             "account":{"acct":"%4$s","display_name":"%4$s","discoverable":true,"noindex":false,
              "note":"","url":"https://%3$s/@%4$s","uri":"https://%3$s/users/%4$s"}}"""
                .formatted(id, parent, host, user, id % 60));
  }

  private static byte[] context(JsonNode... statuses) {
    StringJoiner listed = new StringJoiner(",", "{\"ancestors\":[],\"descendants\":[", "]}");
    for (JsonNode status : statuses) {
      listed.add(status.toString());
    }
    return listed.toString().getBytes(StandardCharsets.UTF_8);
  }

  private List<RemoteNoteParser.Parsed> answered(int times) {
    ArgumentCaptor<RemoteNoteParser.Parsed> kept =
        ArgumentCaptor.forClass(RemoteNoteParser.Parsed.class);
    verify(intake, times(times)).answering(any(), kept.capture());
    return kept.getAllValues();
  }

  @Test
  void anyPublicReplyIsTakenUnlessItsAccountSaysNoBot() {
    assertThat(ThreadReplies.accepts(reply(201, 100, ORIGIN, "aoi"))).isTrue();
    assertThat(ThreadReplies.accepts(reply(201, 100, ELSEWHERE, "aoi"))).isTrue();
    ObjectNode hidden = reply(201, 100, ORIGIN, "aoi");
    ((ObjectNode) hidden.get("account")).put("discoverable", false).put("noindex", true);
    assertThat(ThreadReplies.accepts(hidden)).isTrue();

    ObjectNode noBot = reply(201, 100, ORIGIN, "aoi");
    ((ObjectNode) noBot.get("account")).put("note", "<p>hello #NoBot</p>");
    assertThat(ThreadReplies.accepts(noBot)).isFalse();
    ObjectNode linkedNoBot = reply(201, 100, ORIGIN, "aoi");
    ((ObjectNode) linkedNoBot.get("account"))
        .put(
            "note",
            "<p>hi <a href=\"https://thread.example/tags/nobot\" class=\"mention hashtag\">"
                + "#<span>nobot</span></a></p>");
    assertThat(ThreadReplies.accepts(linkedNoBot)).isFalse();

    for (String visibility : List.of("unlisted", "private", "direct")) {
      ObjectNode quiet = reply(201, 100, ORIGIN, "aoi");
      quiet.put("visibility", visibility);
      assertThat(ThreadReplies.accepts(quiet)).isFalse();
    }
  }

  @Test
  void aReplyIsKeptUnderWhatItAnswersAndMarkedAsThatThreadsInOneTransaction() {
    String first = uri(ORIGIN, "aoi", 201);
    String nested = uri(ORIGIN, "rin", 204);
    when(remoteNotes.exists(first)).thenReturn(false, true);
    when(intake.answering(any(), any())).thenReturn(Optional.of(41L), Optional.of(42L));

    OptionalInt kept =
        replies()
            .keep(THREAD, context(reply(204, 201, ORIGIN, "rin"), reply(201, 100, ORIGIN, "aoi")));

    assertThat(kept).hasValue(2);
    List<RemoteNoteParser.Parsed> notes = answered(2);
    assertThat(notes).extracting(RemoteNoteParser.Parsed::uri).containsExactly(first, nested);
    assertThat(notes)
        .extracting(RemoteNoteParser.Parsed::inReplyToUri)
        .containsExactly(ASKED, first);
    assertThat(notes.getFirst().body()).isEqualTo("reply 201");
    assertThat(notes.getFirst().language()).isEqualTo("ko");
    verify(relayed).markAnswer(41L, 7L, KEPT_AT);
    verify(relayed).markAnswer(42L, 7L, KEPT_AT);
    verify(transactions, times(2)).commit(any());
    verify(remoteNotes, never()).preview(any(), any(), anyBoolean(), any());
    verifyNoInteractions(resolver);
  }

  @Test
  void aReplyAlreadyHereOrAnsweringOneThatWasNotKeptIsLeftOut() {
    when(remoteNotes.exists(uri(ORIGIN, "aoi", 201))).thenReturn(true);
    when(confirmation.confirmed(uri(ELSEWHERE, "mio", 202))).thenReturn(Optional.empty());

    OptionalInt kept =
        replies()
            .keep(
                THREAD,
                context(
                    reply(201, 100, ORIGIN, "aoi"),
                    reply(202, 100, ELSEWHERE, "mio"),
                    reply(203, 202, ORIGIN, "rin"),
                    reply(205, 999, ORIGIN, "rin")));

    assertThat(kept).hasValue(0);
    verify(intake, never()).answering(any(), any());
    verify(relayed, never()).markAnswer(any(), any(), any());
    verify(confirmation, times(1)).confirmed(any());
  }

  @Test
  void aReplyWrittenOnAThirdServerIsKeptAsThatServerGivesItOnceItConfirmsIt() {
    String elsewhere = uri(ELSEWHERE, "mio", 202);
    String mio = "https://" + ELSEWHERE + "/users/mio";
    when(confirmation.confirmed(elsewhere))
        .thenReturn(Optional.of(confirmed(elsewhere, mio, ASKED)));
    when(intake.answering(any(), any())).thenReturn(Optional.of(41L));

    assertThat(replies().keep(THREAD, context(reply(202, 100, ELSEWHERE, "mio")))).hasValue(1);

    ArgumentCaptor<RemoteActorEntity> author = ArgumentCaptor.forClass(RemoteActorEntity.class);
    ArgumentCaptor<RemoteNoteParser.Parsed> note =
        ArgumentCaptor.forClass(RemoteNoteParser.Parsed.class);
    verify(intake).answering(author.capture(), note.capture());
    assertThat(author.getValue().getActorUri()).isEqualTo(mio);
    assertThat(note.getValue().body()).isEqualTo("from its own server");
    assertThat(note.getValue().inReplyToUri()).isEqualTo(ASKED);
    verify(relayed).markAnswer(41L, 7L, KEPT_AT);
  }

  @Test
  void onceTheDaysAuthorLookupsAreSpentAThirdServerIsAskedOnlyAboutAccountsAlreadyKnown() {
    String aoi = "https://" + ORIGIN + "/users/aoi";
    String known = uri(ELSEWHERE, "mio", 202);
    String mio = "https://" + ELSEWHERE + "/users/mio";
    String stranger = "https://" + ELSEWHERE + "/users/rin";
    when(actors.findByActorUri(aoi)).thenReturn(Optional.empty());
    when(resolver.byActorUri(aoi)).thenReturn(Optional.of(actor(aoi, ORIGIN)));
    when(actors.findByActorUri(stranger)).thenReturn(Optional.empty());
    when(confirmation.confirmed(known)).thenReturn(Optional.of(confirmed(known, mio, ASKED)));
    when(intake.answering(any(), any())).thenReturn(Optional.of(41L), Optional.of(42L));

    OptionalInt kept =
        replies(0, 1)
            .keep(
                THREAD,
                context(
                    reply(201, 100, ORIGIN, "aoi"),
                    reply(202, 100, ELSEWHERE, "mio"),
                    reply(203, 100, ELSEWHERE, "rin")));

    assertThat(kept).hasValue(2);
    verify(confirmation).confirmed(known);
    verify(confirmation, never()).confirmed(uri(ELSEWHERE, "rin", 203));
  }

  @Test
  void aThirdServersReplyIsLeftOutWhenNotConfirmedOrWhenWhatItAnswersIsNotHereOrItAlreadyIs() {
    String unconfirmed = uri(ELSEWHERE, "mio", 202);
    String elsewhereParent = uri(ELSEWHERE, "rin", 203);
    String already = uri(ELSEWHERE, "aoi", 204);
    String canonical = "https://" + ELSEWHERE + "/notes/204";
    when(confirmation.confirmed(unconfirmed)).thenReturn(Optional.empty());
    when(confirmation.confirmed(elsewhereParent))
        .thenReturn(
            Optional.of(
                confirmed(
                    elsewhereParent,
                    "https://" + ELSEWHERE + "/users/rin",
                    "https://third.example/users/x/statuses/1")));
    when(confirmation.confirmed(already))
        .thenReturn(
            Optional.of(confirmed(canonical, "https://" + ELSEWHERE + "/users/aoi", ASKED)));
    lenient().when(remoteNotes.exists(canonical)).thenReturn(true);

    OptionalInt kept =
        replies()
            .keep(
                THREAD,
                context(
                    reply(202, 100, ELSEWHERE, "mio"),
                    reply(203, 100, ELSEWHERE, "rin"),
                    reply(204, 100, ELSEWHERE, "aoi")));

    assertThat(kept).hasValue(0);
    verify(intake, never()).answering(any(), any());
    verifyNoInteractions(actors, resolver);
  }

  @Test
  void aReplyThatNamesAMemberHereIsLeftToItsOwnDelivery() {
    ObjectNode naming = reply(201, 100, ORIGIN, "aoi");
    naming
        .putArray("mentions")
        .addObject()
        .put("acct", "min@kurl.me")
        .put("url", "https://kurl.me/@min");

    assertThat(replies().keep(THREAD, context(naming))).hasValue(0);
    verify(intake, never()).answering(any(), any());
  }

  @Test
  void onlyTheOldestRepliesUpToTheThreadsLimitAreKept() {
    when(intake.answering(any(), any())).thenReturn(Optional.of(41L), Optional.of(42L));

    OptionalInt kept =
        replies(2, 0)
            .keep(
                THREAD,
                context(
                    reply(203, 100, ORIGIN, "rin"),
                    reply(201, 100, ORIGIN, "aoi"),
                    reply(202, 100, ORIGIN, "mio")));

    assertThat(kept).hasValue(2);
    assertThat(answered(2))
        .extracting(RemoteNoteParser.Parsed::uri)
        .containsExactly(uri(ORIGIN, "aoi", 201), uri(ORIGIN, "mio", 202));
  }

  @Test
  void anAuthorNotKnownHereIsLookedUpWithinTheDaysBudgetAndAKnownOneIsNot() {
    String aoi = "https://" + ORIGIN + "/users/aoi";
    String mio = "https://" + ORIGIN + "/users/mio";
    when(actors.findByActorUri(aoi)).thenReturn(Optional.empty());
    when(actors.findByActorUri(mio)).thenReturn(Optional.empty());
    when(resolver.byActorUri(aoi)).thenReturn(Optional.of(actor(aoi, ORIGIN)));
    when(intake.answering(any(), any())).thenReturn(Optional.of(41L), Optional.of(42L));

    OptionalInt kept =
        replies(0, 1)
            .keep(
                THREAD,
                context(
                    reply(201, 100, ORIGIN, "aoi"),
                    reply(202, 100, ORIGIN, "mio"),
                    reply(203, 100, ORIGIN, "rin")));

    assertThat(kept).hasValue(2);
    assertThat(answered(2))
        .extracting(RemoteNoteParser.Parsed::uri)
        .containsExactly(uri(ORIGIN, "aoi", 201), uri(ORIGIN, "rin", 203));
    verify(resolver).byActorUri(aoi);
    verify(resolver, never()).byActorUri(mio);
  }

  @Test
  void aReplyWhoseAuthorCannotBeFoundIsOnAnotherServerOrSaysNoBotIsLeftOut() {
    String aoi = "https://" + ORIGIN + "/users/aoi";
    String mio = "https://" + ORIGIN + "/users/mio";
    String rin = "https://" + ORIGIN + "/users/rin";
    String elsewhere = uri(ELSEWHERE, "yui", 205);
    String yui = "https://" + ELSEWHERE + "/users/yui";
    when(actors.findByActorUri(aoi)).thenReturn(Optional.empty());
    when(resolver.byActorUri(aoi)).thenReturn(Optional.empty());
    when(actors.findByActorUri(mio)).thenReturn(Optional.of(actor(mio, ELSEWHERE)));
    when(actors.findByActorUri(rin)).thenReturn(Optional.of(actor(rin, ORIGIN, true)));
    ObjectNode copied = reply(204, 100, ORIGIN, "sora");
    ((ObjectNode) copied.get("account")).put("uri", "https://" + ELSEWHERE + "/users/sora");
    when(confirmation.confirmed(elsewhere))
        .thenReturn(Optional.of(confirmed(elsewhere, yui, ASKED)));
    when(actors.findByActorUri(yui)).thenReturn(Optional.of(actor(yui, ELSEWHERE, true)));

    OptionalInt kept =
        replies()
            .keep(
                THREAD,
                context(
                    reply(201, 100, ORIGIN, "aoi"),
                    reply(202, 100, ORIGIN, "mio"),
                    reply(203, 100, ORIGIN, "rin"),
                    copied,
                    reply(205, 100, ELSEWHERE, "yui")));

    assertThat(kept).hasValue(0);
    verify(intake, never()).answering(any(), any());
    verify(actors, never()).findByActorUri("https://" + ELSEWHERE + "/users/sora");
  }

  @Test
  void aReplyThatCannotBeReadOrWasNotStoredCountsForNothing() {
    ObjectNode undated = reply(201, 100, ORIGIN, "aoi");
    undated.remove("created_at");
    ObjectNode idless = reply(202, 100, ORIGIN, "mio");
    idless.remove("id");
    when(intake.answering(any(), any())).thenReturn(Optional.empty());

    OptionalInt kept =
        replies().keep(THREAD, context(undated, idless, reply(203, 100, ORIGIN, "rin")));

    assertThat(kept).hasValue(0);
    assertThat(answered(1))
        .extracting(RemoteNoteParser.Parsed::uri)
        .containsExactly(uri(ORIGIN, "rin", 203));
    verify(actors, times(1)).findByActorUri(anyString());
    verify(relayed, never()).markAnswer(any(), any(), any());
  }

  @Test
  void aKeptReplyTheServerNoLongerListsIsRemoved() {
    String listed = uri(ORIGIN, "aoi", 201);
    String gone = uri(ORIGIN, "mio", 299);
    when(remoteNotes.exists(listed)).thenReturn(true);
    when(relayed.answersOf(7L)).thenReturn(List.of(41L, 42L, 43L));
    when(remoteNotes.target(41L)).thenReturn(Optional.of(new RemoteNotes.Target(listed, 5L, true)));
    when(remoteNotes.target(42L)).thenReturn(Optional.of(new RemoteNotes.Target(gone, 6L, true)));
    when(remoteNotes.target(43L)).thenReturn(Optional.empty());

    assertThat(replies().keep(THREAD, context(reply(201, 100, ORIGIN, "aoi")))).hasValue(0);

    verify(remoteNotes).retract(6L, 42L, gone);
    verify(remoteNotes, times(1)).retract(any(), any(), any());
  }

  @Test
  void aListLongEnoughToHaveBeenCutShortRemovesNothing() {
    JsonNode[] full = new JsonNode[ThreadReplies.MASTODON_LISTS_AT_MOST];
    for (int i = 0; i < full.length; i++) {
      full[i] = reply(300 + i, 100, ELSEWHERE, "mio");
    }
    JsonNode[] oneShort = Arrays.copyOf(full, full.length - 1);

    assertThat(replies().keep(THREAD, context(full))).hasValue(0);
    verify(relayed, never()).answersOf(any());

    assertThat(replies().keep(THREAD, context(oneShort))).hasValue(0);
    verify(relayed).answersOf(7L);
  }

  @Test
  void anAnswerThatIsNotAThreadIsToldApart() {
    ThreadReplies replies = replies();

    assertThat(replies.keep(THREAD, "nope".getBytes(StandardCharsets.UTF_8))).isEmpty();
    assertThat(replies.keep(THREAD, "{}".getBytes(StandardCharsets.UTF_8))).isEmpty();
    assertThat(replies.keep(THREAD, "{\"descendants\":{}}".getBytes(StandardCharsets.UTF_8)))
        .isEmpty();
    verifyNoInteractions(intake, relayed);
  }
}
