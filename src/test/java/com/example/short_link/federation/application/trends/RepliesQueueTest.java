package com.example.short_link.federation.application.trends;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class RepliesQueueTest {

  private static final class MovingClock extends Clock {
    private Instant now = Instant.parse("2026-12-09T03:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private final MovingClock clock = new MovingClock();

  private RepliesQueue queue(boolean enabled, int size) {
    return new RepliesQueue(
        new RepliesProperties(enabled, 0, 0, 0, 0, Duration.ofHours(6), null, null, size), clock);
  }

  @Test
  void nothingIsQueuedWhileTheSwitchIsOff() {
    RepliesQueue queue = queue(false, 0);

    queue.opened(7L);

    assertThat(queue.poll()).isNull();
  }

  @Test
  void anOpenedNoteIsQueuedOnceUntilItsCooldownHasPassed() throws InterruptedException {
    RepliesQueue queue = queue(true, 0);

    queue.opened(7L);
    queue.opened(7L);
    queue.opened(8L);
    assertThat(queue.poll()).isEqualTo(7L);
    assertThat(queue.next(Duration.ofMillis(1))).isEqualTo(8L);
    assertThat(queue.next(Duration.ofMillis(1))).isNull();

    clock.now = clock.now.plus(Duration.ofHours(6).minusSeconds(1));
    queue.opened(7L);
    assertThat(queue.poll()).isNull();

    clock.now = clock.now.plusSeconds(1);
    queue.opened(7L);
    assertThat(queue.poll()).isEqualTo(7L);
  }

  @Test
  void aNoteTheFullQueueTurnedAwayMayComeAgain() {
    RepliesQueue queue = queue(true, 1);

    queue.opened(7L);
    queue.opened(8L);
    assertThat(queue.poll()).isEqualTo(7L);
    assertThat(queue.poll()).isNull();

    queue.opened(8L);
    assertThat(queue.poll()).isEqualTo(8L);
  }

  @Test
  void whatWasQueuedIsForgottenOnceTooManyNotesAreRemembered() {
    RepliesQueue queue = queue(true, RepliesQueue.REMEMBERED + 2);
    for (long note = 1; note <= RepliesQueue.REMEMBERED; note++) {
      queue.opened(note);
    }
    queue.opened(1L);
    queue.opened(RepliesQueue.REMEMBERED + 1L);
    queue.opened(1L);

    int queued = 0;
    while (queue.poll() != null) {
      queued++;
    }
    assertThat(queued).isEqualTo(RepliesQueue.REMEMBERED + 2);
  }
}
