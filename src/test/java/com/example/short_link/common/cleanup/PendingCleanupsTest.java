package com.example.short_link.common.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class PendingCleanupsTest {

  private final AtomicBoolean storeIsAway = new AtomicBoolean();
  private final List<String> applied = new ArrayList<>();
  private final List<String> attempted = new ArrayList<>();

  private Runnable cleanup(String name) {
    return () -> {
      attempted.add(name);
      if (storeIsAway.get()) {
        throw new IllegalStateException("store is away");
      }
      applied.add(name);
    };
  }

  private Runnable neverWorks(String name) {
    return () -> {
      attempted.add(name);
      throw new IllegalStateException(name + " cannot be applied");
    };
  }

  @Test
  void aCleanupThatWorksRunsOnceAndLeavesNothingWaiting() {
    PendingCleanups cleanups = new PendingCleanups(10);

    cleanups.run("cache link", "a", cleanup("a"));
    cleanups.retry();

    assertThat(applied).containsExactly("a");
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void aCleanupThatFailsDoesNotFailItsCallerAndIsAppliedOnceTheStoreIsBack() {
    PendingCleanups cleanups = new PendingCleanups(10);
    storeIsAway.set(true);

    cleanups.run("cache link", "a", cleanup("a"));
    cleanups.run("cache link", "b", cleanup("b"));
    cleanups.retry();

    assertThat(applied).isEmpty();
    assertThat(cleanups.size()).isEqualTo(2);

    storeIsAway.set(false);
    cleanups.retry();

    assertThat(applied).containsExactlyInAnyOrder("a", "b");
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void whileTheStoreIsAwayARetryPassStopsAtItsFirstFailure() {
    PendingCleanups cleanups = new PendingCleanups(10);
    storeIsAway.set(true);
    cleanups.run("cache link", "a", cleanup("a"));
    cleanups.run("cache link", "b", cleanup("b"));
    cleanups.run("cache link", "c", cleanup("c"));
    attempted.clear();

    cleanups.retry();

    assertThat(attempted).hasSize(1);
    assertThat(cleanups.size()).isEqualTo(3);
  }

  @Test
  void aCleanupThatKeepsFailingGoesBehindTheRestInsteadOfHoldingThemUp() {
    PendingCleanups cleanups = new PendingCleanups(10);
    cleanups.run("cache link", "stuck", neverWorks("stuck"));
    storeIsAway.set(true);
    cleanups.run("cache link", "a", cleanup("a"));
    cleanups.run("cache link", "b", cleanup("b"));
    storeIsAway.set(false);

    cleanups.retry();
    cleanups.retry();

    assertThat(applied).containsExactly("a", "b");
    assertThat(cleanups.size()).isEqualTo(1);
  }

  @Test
  void theSameCleanupAskedTwiceWaitsOnce() {
    PendingCleanups cleanups = new PendingCleanups(10);
    storeIsAway.set(true);

    cleanups.run("cache link", "a", cleanup("a"));
    cleanups.run("cache link", "a", cleanup("a"));

    assertThat(cleanups.size()).isEqualTo(1);
  }

  @Test
  void aLaterRunThatWorksClearsTheSameCleanupStillWaiting() {
    PendingCleanups cleanups = new PendingCleanups(10);
    storeIsAway.set(true);
    cleanups.run("cache link", "a", cleanup("a"));
    storeIsAway.set(false);

    cleanups.run("cache link", "a", cleanup("a"));

    assertThat(cleanups.size()).isZero();
  }

  @Test
  void pastTheCapAFailedCleanupIsDroppedWhileOnesAlreadyWaitingStay() {
    PendingCleanups cleanups = new PendingCleanups(2);
    storeIsAway.set(true);

    cleanups.run("cache link", "a", cleanup("a"));
    cleanups.run("cache link", "b", cleanup("b"));
    cleanups.run("cache link", "c", cleanup("c"));
    cleanups.run("cache link", "a", cleanup("a"));
    storeIsAway.set(false);
    cleanups.retry();

    assertThat(applied).containsExactly("a", "b");
  }

  @Test
  void aCapOfZeroKeepsNothingSoNothingIsRetried() {
    PendingCleanups cleanups = new PendingCleanups(0);
    storeIsAway.set(true);

    cleanups.run("cache link", "a", cleanup("a"));
    storeIsAway.set(false);
    cleanups.retry();

    assertThat(applied).isEmpty();
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void settlingAppliesOnlyThatOwnersWaitingCleanups() {
    PendingCleanups cleanups = new PendingCleanups(10);
    storeIsAway.set(true);
    cleanups.run("sessions of user 7", "all", cleanup("7 all"));
    cleanups.run("sessions of user 7", "token x", cleanup("7 token"));
    cleanups.run("sessions of user 8", "all", cleanup("8 all"));
    storeIsAway.set(false);

    cleanups.settle("sessions of user 7");

    assertThat(applied).containsExactly("7 all", "7 token");
    assertThat(cleanups.size()).isEqualTo(1);
  }

  @Test
  void settlingWhileTheStoreIsStillAwayThrowsAndKeepsTheCleanupWaiting() {
    PendingCleanups cleanups = new PendingCleanups(10);
    storeIsAway.set(true);
    cleanups.run("sessions of user 7", "all", cleanup("7 all"));

    assertThatThrownBy(() -> cleanups.settle("sessions of user 7"))
        .isInstanceOf(IllegalStateException.class);

    assertThat(cleanups.size()).isEqualTo(1);
  }

  @Test
  void composePassesTheCapWithTheDefaultTheApplicationReads() throws IOException {
    String application = Files.readString(Path.of("src/main/resources/application.yml"));
    String compose = Files.readString(Path.of("deploy/docker-compose.yml"));
    String example = Files.readString(Path.of("deploy/.env.example"));

    assertThat(application).contains("max: ${PENDING_CLEANUPS_MAX:10000}");
    assertThat(compose).contains("PENDING_CLEANUPS_MAX: ${PENDING_CLEANUPS_MAX:-10000}");
    assertThat(example).contains("PENDING_CLEANUPS_MAX=10000");
  }
}
