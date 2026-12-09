package com.example.short_link.federation.application.trends;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.federation.application.FederationHttp;
import com.example.short_link.federation.application.signature.Signer;
import com.example.short_link.federation.application.signature.SigningKeys;
import com.example.short_link.federation.domain.ServerBlockSeverity;
import com.example.short_link.federation.domain.repository.FederationDomainBlockRepository;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RemoteRepliesTest {

  private static final Instant NOW = Instant.parse("2026-12-09T03:00:00Z");
  private static final Duration PATIENCE = Duration.ofSeconds(4);
  private static final String HOST = "thread.example";
  private static final URI CONTEXT =
      URI.create("https://thread.example/api/v1/statuses/100/context");
  private static final RemoteNoteReachRepository.Thread THREAD =
      new RemoteNoteReachRepository.Thread(
          7L, HOST, "100", "https://thread.example/users/yui/statuses/100");
  private static final byte[] BODY = "{\"descendants\":[]}".getBytes(StandardCharsets.UTF_8);

  @Mock private RemoteNoteReachRepository reach;
  @Mock private ThreadReplies replies;
  @Mock private FederationHttp http;
  @Mock private SigningKeys signingKeys;
  @Mock private FederationDomainBlockRepository serverBlocks;

  private final Signer instance = new Signer("https://kurl.me/ap/instance#main-key", null);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final MovingClock clock = new MovingClock(NOW);

  private static final class MovingClock extends Clock {
    private Instant now;

    MovingClock(Instant now) {
      this.now = now;
    }

    void pass(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(now, zone);
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @BeforeEach
  void aNoteWhoseServerCountsMoreRepliesThanAreHere() {
    lenient().when(signingKeys.forInstance()).thenReturn(instance);
    lenient().when(serverBlocks.severityFor(anyString())).thenReturn(Optional.empty());
    lenient().when(reach.threadWithMoreReplies(7L)).thenReturn(Optional.of(THREAD));
  }

  private RemoteReplies remote(boolean enabled, int perDay) {
    RepliesProperties props =
        new RepliesProperties(enabled, perDay, 0, 0, null, Duration.ZERO, PATIENCE, 0);
    return new RemoteReplies(
        props,
        new RepliesBudget(props, clock),
        reach,
        replies,
        http,
        signingKeys,
        serverBlocks,
        meters,
        clock);
  }

  private RemoteReplies remote() {
    return remote(true, 0);
  }

  private void answers(FederationHttp.Result result) {
    when(http.getJson(CONTEXT, instance, PATIENCE)).thenReturn(result);
  }

  private double counted(String result) {
    return meters.counter("federation_replies", "result", result).count();
  }

  @Test
  void nothingIsAskedWhileTheSwitchIsOff() {
    assertThat(remote(false, 0).ask(7L)).isEqualTo("off");

    verifyNoInteractions(reach, http, replies);
    assertThat(counted("off")).isEqualTo(1);
  }

  @Test
  void aNoteWithNothingMoreOnItsServerIsNotAskedAbout() {
    when(reach.threadWithMoreReplies(8L)).thenReturn(Optional.empty());

    assertThat(remote().ask(8L)).isEqualTo("nothing-more");

    verifyNoInteractions(http, replies);
  }

  @Test
  void theNotesOwnServerIsAskedForItsThreadAndTheRepliesItListsAreKept() {
    answers(new FederationHttp.Result.Ok(200, BODY));
    when(replies.keep(THREAD, BODY)).thenReturn(OptionalInt.of(2), OptionalInt.of(0));
    RemoteReplies remote = remote();

    assertThat(remote.ask(7L)).isEqualTo("kept");
    assertThat(remote.ask(7L)).isEqualTo("none-kept");

    assertThat(meters.counter("federation_replies_kept").count()).isEqualTo(2);
    assertThat(meters.counter("federation_replies_requests", "host", HOST).count()).isEqualTo(2);
    assertThat(counted("kept")).isEqualTo(1);
    assertThat(counted("none-kept")).isEqualTo(1);
  }

  @Test
  void aServerThatLimitsOrDeniesIsLeftAloneForAnHourAndOneThatAnswersStartsOver() {
    RemoteReplies remote = remote();
    for (int status : new int[] {429, 401, 403}) {
      answers(new FederationHttp.Result.Failed(status, "no"));
      assertThat(remote.ask(7L)).isEqualTo("limited");
      assertThat(remote.ask(7L)).isEqualTo("resting");
      clock.pass(Duration.ofMinutes(61));
      answers(new FederationHttp.Result.Ok(200, BODY));
      when(replies.keep(THREAD, BODY)).thenReturn(OptionalInt.of(0));
      assertThat(remote.ask(7L)).isEqualTo("none-kept");
    }

    verify(http, times(6)).getJson(any(), any(), any());
  }

  @Test
  void aServerThatFailsOtherwiseOrAnswersSomethingElseIsNotRested() {
    RemoteReplies remote = remote();
    answers(new FederationHttp.Result.Failed(500, "down"));
    assertThat(remote.ask(7L)).isEqualTo("unanswered");
    answers(new FederationHttp.Result.Unreachable("timeout"));
    assertThat(remote.ask(7L)).isEqualTo("unanswered");
    answers(new FederationHttp.Result.Ok(200, BODY));
    when(replies.keep(THREAD, BODY)).thenReturn(OptionalInt.empty());
    assertThat(remote.ask(7L)).isEqualTo("malformed");

    verify(http, times(3)).getJson(eq(CONTEXT), any(), any());
    assertThat(meters.counter("federation_replies_kept").count()).isZero();
  }

  @Test
  void aBlockedServerIsNotAsked() {
    when(serverBlocks.severityFor(HOST)).thenReturn(Optional.of(ServerBlockSeverity.LIMIT));

    assertThat(remote().ask(7L)).isEqualTo("blocked");

    verifyNoInteractions(http, replies);
  }

  @Test
  void noMoreThreadsAreAskedForOnceTheDaysBudgetIsSpent() {
    answers(new FederationHttp.Result.Ok(200, BODY));
    when(replies.keep(THREAD, BODY)).thenReturn(OptionalInt.of(0));
    RemoteReplies remote = remote(true, 1);

    assertThat(remote.ask(7L)).isEqualTo("none-kept");
    assertThat(remote.ask(7L)).isEqualTo("capped");

    verify(http, times(1)).getJson(any(), any(), any());
  }
}
