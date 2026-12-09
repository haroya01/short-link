package com.example.short_link.federation.application.trends;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

@Component
class RepliesBudget {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final RepliesProperties props;
  private final Clock clock;
  private final HostRest rests;

  private LocalDate day;
  private int threadsToday;
  private int authorsToday;
  private int confirmsToday;

  RepliesBudget(RepliesProperties props, Clock clock) {
    this.props = props;
    this.clock = clock;
    this.rests = new HostRest(clock);
  }

  synchronized boolean thread() {
    today();
    if (threadsToday >= props.perDay()) {
      return false;
    }
    threadsToday++;
    return true;
  }

  synchronized boolean author() {
    today();
    if (authorsToday >= props.authorsPerDay()) {
      return false;
    }
    authorsToday++;
    return true;
  }

  synchronized boolean authorLeft() {
    today();
    return authorsToday < props.authorsPerDay();
  }

  synchronized boolean confirm() {
    today();
    if (confirmsToday >= props.confirmsPerDay()) {
      return false;
    }
    confirmsToday++;
    return true;
  }

  boolean resting(String host) {
    return rests.resting(host, clock.instant());
  }

  Duration rest(String host) {
    return rests.rest(host);
  }

  void answered(String host) {
    rests.answered(host);
  }

  void pause() {
    try {
      Thread.sleep(props.pause());
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
    }
  }

  private void today() {
    LocalDate today = LocalDate.now(clock.withZone(SEOUL));
    if (!today.equals(day)) {
      day = today;
      threadsToday = 0;
      authorsToday = 0;
      confirmsToday = 0;
    }
  }
}
