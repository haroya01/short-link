package com.example.short_link.federation.application.trends;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.federation.application.ActivityStreams;
import com.example.short_link.federation.application.FederationHttp;
import com.example.short_link.federation.application.FederationProperties;
import com.example.short_link.federation.application.FederationUrls;
import com.example.short_link.federation.application.RemoteNoteParser;
import com.example.short_link.federation.application.signature.Signer;
import com.example.short_link.federation.application.signature.SigningKeys;
import com.example.short_link.federation.domain.ServerBlockSeverity;
import com.example.short_link.federation.domain.repository.FederationDomainBlockRepository;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@ExtendWith(MockitoExtension.class)
class ReplyConfirmationTest {

  private static final Duration PATIENCE = Duration.ofSeconds(4);
  private static final String HOST = "elsewhere.example";
  private static final String ACTOR = "https://elsewhere.example/users/mio";
  private static final String REPLY = "https://elsewhere.example/users/mio/statuses/202";
  private static final String PARENT = "https://thread.example/users/yui/statuses/100";
  private static final FederationUrls URLS =
      new FederationUrls(new FederationProperties("https://kurl.me", "https://blog.kurl.me"));
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Mock private FederationHttp http;
  @Mock private SigningKeys signingKeys;
  @Mock private FederationDomainBlockRepository serverBlocks;

  private final Signer instance = new Signer("https://kurl.me/ap/instance#main-key", null);

  @BeforeEach
  void keys() {
    lenient().when(signingKeys.forInstance()).thenReturn(instance);
    lenient().when(serverBlocks.severityFor(anyString())).thenReturn(Optional.empty());
  }

  private ReplyConfirmation confirmation(int confirmsPerDay) {
    RepliesProperties props =
        new RepliesProperties(true, 0, 0, 0, confirmsPerDay, null, Duration.ZERO, PATIENCE, 0);
    Clock clock = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneOffset.UTC);
    return new ReplyConfirmation(
        props,
        new RepliesBudget(props, clock),
        http,
        signingKeys,
        serverBlocks,
        new RemoteNoteParser(URLS),
        JSON);
  }

  private ReplyConfirmation confirmation() {
    return confirmation(0);
  }

  private static ObjectNode note() {
    return (ObjectNode)
        JSON.readTree(
            """
            {"id":"%s","type":"Note","attributedTo":"%s","to":["%s"],"inReplyTo":"%s",
             "content":"<p>from its own server</p>","published":"2026-12-08T10:22:00Z"}"""
                .formatted(REPLY, ACTOR, ActivityStreams.PUBLIC, PARENT));
  }

  private void answers(String body) {
    answers(
        new FederationHttp.Result.Ok(
            200, body.getBytes(StandardCharsets.UTF_8), "application/activity+json"));
  }

  private void answers(FederationHttp.Result result) {
    when(http.get(URI.create(REPLY), instance, PATIENCE)).thenReturn(result);
  }

  @Test
  void aReplyIsTakenAsItsAuthorsOwnServerGivesIt() {
    answers(note().toString());

    ReplyConfirmation.Confirmed confirmed = confirmation().confirmed(REPLY).orElseThrow();

    assertThat(confirmed.actorUri()).isEqualTo(ACTOR);
    assertThat(confirmed.note().uri()).isEqualTo(REPLY);
    assertThat(confirmed.note().body()).isEqualTo("from its own server");
    assertThat(confirmed.note().inReplyToUri()).isEqualTo(PARENT);
  }

  @Test
  void whatThatServerDoesNotGiveAsAPublicNoteOfItsOwnIsNotTaken() {
    ObjectNode elsewhereId = note();
    elsewhereId.put("id", "https://third.example/users/mio/statuses/202");
    ObjectNode elsewhereAuthor = note();
    elsewhereAuthor.put("attributedTo", "https://third.example/users/mio");
    ObjectNode authorless = note();
    authorless.remove("attributedTo");
    ObjectNode person = note();
    person.put("type", "Person");
    ObjectNode quiet = note();
    quiet.putArray("to").add(ACTOR + "/followers");
    ObjectNode undated = note();
    undated.remove("published");
    ObjectNode namingUs = note();
    namingUs.putArray("cc").add(URLS.actor("0123456789abcdef0123456789abcdef"));
    ReplyConfirmation confirmation = confirmation();

    for (ObjectNode refused :
        new ObjectNode[] {
          elsewhereId, elsewhereAuthor, authorless, person, quiet, undated, namingUs
        }) {
      answers(refused.toString());
      assertThat(confirmation.confirmed(REPLY)).as(refused.toString()).isEmpty();
    }
    answers("not json");
    assertThat(confirmation.confirmed(REPLY)).isEmpty();
    answers(new FederationHttp.Result.Ok(200, note().toString().getBytes(StandardCharsets.UTF_8)));
    assertThat(confirmation.confirmed(REPLY)).isEmpty();
  }

  @Test
  void aReplyItsServerNoLongerHasOrCannotGiveIsSkippedWithoutRestingThatServer() {
    ReplyConfirmation confirmation = confirmation();

    answers(new FederationHttp.Result.Failed(404, "gone"));
    assertThat(confirmation.confirmed(REPLY)).isEmpty();
    answers(new FederationHttp.Result.Failed(500, "down"));
    assertThat(confirmation.confirmed(REPLY)).isEmpty();
    answers(new FederationHttp.Result.Unreachable("timeout"));
    assertThat(confirmation.confirmed(REPLY)).isEmpty();
    answers(note().toString());
    assertThat(confirmation.confirmed(REPLY)).isPresent();

    verify(http, times(4)).get(any(), any(), any());
  }

  @Test
  void aServerThatLimitsOrDeniesIsNotAskedAgainWhileItRests() {
    for (int status : new int[] {429, 401, 403}) {
      ReplyConfirmation confirmation = confirmation();
      answers(new FederationHttp.Result.Failed(status, "no"));

      assertThat(confirmation.confirmed(REPLY)).isEmpty();
      assertThat(confirmation.confirmed(REPLY)).isEmpty();
    }

    verify(http, times(3)).get(any(), any(), any());
  }

  @Test
  void aBlockedServerOrAnAddressThatIsNotASecureOneIsNotAsked() {
    when(serverBlocks.severityFor(HOST)).thenReturn(Optional.of(ServerBlockSeverity.LIMIT));
    ReplyConfirmation confirmation = confirmation(1);

    assertThat(confirmation.confirmed(REPLY)).isEmpty();
    assertThat(confirmation.confirmed("http://elsewhere.example/users/mio/statuses/202")).isEmpty();
    assertThat(confirmation.confirmed("https://elsewhere.example/" + "x".repeat(600))).isEmpty();
    assertThat(confirmation.confirmed("https://")).isEmpty();
    assertThat(confirmation.confirmed(null)).isEmpty();
    verifyNoInteractions(http);

    when(serverBlocks.severityFor(HOST)).thenReturn(Optional.empty());
    assertThat(confirmation.confirmed("http://elsewhere.example/users/mio/statuses/202")).isEmpty();
    verifyNoInteractions(http);
    answers(note().toString());
    assertThat(confirmation.confirmed(REPLY)).isPresent();
  }

  @Test
  void noMoreRepliesAreAskedAboutOnceTheDaysBudgetIsSpent() {
    answers(note().toString());
    ReplyConfirmation confirmation = confirmation(1);

    assertThat(confirmation.confirmed(REPLY)).isPresent();
    assertThat(confirmation.confirmed(REPLY)).isEmpty();

    verify(http, times(1)).get(any(), any(), any());
  }
}
