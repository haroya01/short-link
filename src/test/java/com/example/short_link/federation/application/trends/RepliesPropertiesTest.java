package com.example.short_link.federation.application.trends;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RepliesPropertiesTest {

  @Test
  void whatIsNotSetFallsBackToTheLimitsTheSwitchWasTurnedOnWith() {
    assertThat(new RepliesProperties(false, 0, 0, 0, 0, null, null, null, 0))
        .isEqualTo(
            new RepliesProperties(
                false,
                300,
                20,
                500,
                1_000,
                Duration.ofHours(6),
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                100));
    assertThat(
            new RepliesProperties(
                true, -1, -1, -1, -1, Duration.ofHours(-1), Duration.ofSeconds(-1), null, -1))
        .isEqualTo(
            new RepliesProperties(
                true,
                300,
                20,
                500,
                1_000,
                Duration.ofHours(6),
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                100));
  }

  @Test
  void whatIsSetIsKept() {
    RepliesProperties props =
        new RepliesProperties(
            true, 1, 2, 3, 5, Duration.ZERO, Duration.ZERO, Duration.ofSeconds(9), 4);

    assertThat(props.perDay()).isEqualTo(1);
    assertThat(props.perThread()).isEqualTo(2);
    assertThat(props.authorsPerDay()).isEqualTo(3);
    assertThat(props.confirmsPerDay()).isEqualTo(5);
    assertThat(props.cooldown()).isZero();
    assertThat(props.pause()).isZero();
    assertThat(props.patience()).isEqualTo(Duration.ofSeconds(9));
    assertThat(props.queue()).isEqualTo(4);
  }
}
