package com.example.short_link.federation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.federation.application.trends.RemoteReplies;
import com.example.short_link.federation.application.trends.RepliesProperties;
import com.example.short_link.federation.application.trends.RepliesQueue;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class RepliesWorkerTest {

  private final RemoteReplies replies = mock(RemoteReplies.class);

  private static RepliesProperties props(boolean enabled) {
    return new RepliesProperties(enabled, 0, 0, 0, 0, null, null, null, 0);
  }

  private static RepliesQueue queue() {
    return new RepliesQueue(props(true), Clock.systemUTC());
  }

  private static boolean threadAlive() {
    return Thread.getAllStackTraces().keySet().stream()
        .anyMatch(thread -> thread.getName().equals("kurl-replies"));
  }

  @Test
  void theThreadDoesNotStartWhereTheSwitchOrSchedulingIsOff() {
    for (RepliesWorker worker :
        List.of(
            new RepliesWorker(queue(), replies, props(false), true),
            new RepliesWorker(queue(), replies, props(true), false))) {
      worker.start();
      assertThat(worker.isRunning()).isTrue();
      assertThat(threadAlive()).isFalse();
      worker.stop();
      assertThat(worker.isRunning()).isFalse();
    }
    verifyNoInteractions(replies);
  }

  @Test
  void aStepAsksAboutTheNextQueuedNoteAndSaysWhenNoneWaits() {
    RepliesQueue queue = queue();
    RepliesWorker worker = new RepliesWorker(queue, replies, props(true), false);
    queue.opened(7L);

    assertThat(worker.processNext()).isTrue();
    assertThat(worker.processNext()).isFalse();

    verify(replies).ask(7L);
  }

  @Test
  void itsOwnThreadAsksAboutQueuedNotesPastAFailureUntilStopped() throws InterruptedException {
    RepliesQueue queue = queue();
    when(replies.ask(7L)).thenThrow(new IllegalStateException("boom"));
    when(replies.ask(8L)).thenReturn("kept");
    RepliesWorker worker = new RepliesWorker(queue, replies, props(true), true);

    worker.start();
    queue.opened(7L);
    queue.opened(8L);
    verify(replies, timeout(5_000)).ask(8L);
    worker.stop();

    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (threadAlive() && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(threadAlive()).isFalse();
  }
}
