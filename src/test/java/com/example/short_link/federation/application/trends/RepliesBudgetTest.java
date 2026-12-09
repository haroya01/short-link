package com.example.short_link.federation.application.trends;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class RepliesBudgetTest {

  private static final class MovingClock extends Clock {
    private Instant now = Instant.parse("2026-12-09T14:59:00Z");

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

  private final MovingClock clock = new MovingClock();

  private RepliesBudget budget(Duration pause) {
    return new RepliesBudget(new RepliesProperties(true, 2, 0, 1, null, pause, null, 0), clock);
  }

  @Test
  void threadsAndAuthorsEachHaveADaysBudgetThatStartsOverAtSeoulsMidnight() {
    RepliesBudget budget = budget(Duration.ZERO);

    assertThat(budget.thread()).isTrue();
    assertThat(budget.thread()).isTrue();
    assertThat(budget.thread()).isFalse();
    assertThat(budget.author()).isTrue();
    assertThat(budget.author()).isFalse();

    clock.now = clock.now.plus(Duration.ofMinutes(2));
    assertThat(budget.thread()).isTrue();
    assertThat(budget.author()).isTrue();
    assertThat(budget.author()).isFalse();
  }

  @Test
  void aPauseEndsAtOnceWhenTheWorkerIsStoppedAndLeavesItStopped() {
    RepliesBudget budget = budget(Duration.ofSeconds(30));
    long started = System.nanoTime();

    Thread.currentThread().interrupt();
    budget.pause();

    assertThat(Thread.interrupted()).isTrue();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
    budget(Duration.ZERO).pause();
  }
}
