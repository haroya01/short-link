package com.example.short_link.common.cleanup;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// A cleanup handed here must be safe to run more than once and later than it was asked for. What
// waits lives in this process only: a restart while the store is still away loses it.
@Slf4j
@Component
public class PendingCleanups {

  private record Key(String owner, String name) {}

  private final Map<Key, Runnable> waiting = new LinkedHashMap<>();
  private final int max;

  public PendingCleanups(@Value("${short-link.pending-cleanups.max:10000}") int max) {
    this.max = max;
  }

  public void run(String owner, String name, Runnable cleanup) {
    Key key = new Key(owner, name);
    try {
      cleanup.run();
    } catch (RuntimeException failure) {
      keep(key, cleanup, failure);
      return;
    }
    forget(key);
  }

  // Throws what the cleanup throws, so a caller about to write the owner's state fails instead of
  // letting an older cleanup land on top of that write.
  public void settle(String owner) {
    for (Map.Entry<Key, Runnable> entry : snapshot()) {
      if (entry.getKey().owner().equals(owner)) {
        entry.getValue().run();
        done(entry);
      }
    }
  }

  // One failure ends the pass, so a store that is still away costs one command per tick.
  @Scheduled(fixedDelayString = "${short-link.pending-cleanups.retry-every:PT5S}")
  public void retry() {
    int applied = 0;
    for (Map.Entry<Key, Runnable> entry : snapshot()) {
      try {
        entry.getValue().run();
      } catch (RuntimeException stillFailing) {
        moveBehindTheRest(entry);
        break;
      }
      done(entry);
      applied++;
    }
    if (applied > 0) {
      log.info("{} cleanups applied on retry, {} still wait", applied, size());
    }
  }

  public int size() {
    synchronized (waiting) {
      return waiting.size();
    }
  }

  private void keep(Key key, Runnable cleanup, RuntimeException failure) {
    boolean kept;
    synchronized (waiting) {
      kept = waiting.containsKey(key) || waiting.size() < max;
      if (kept) {
        waiting.put(key, cleanup);
      }
    }
    if (kept) {
      log.warn("cleanup of {} failed and will be retried: {}", key.owner(), failure.toString());
    } else {
      log.error(
          "cleanup of {} failed and is dropped, {} already wait: {}",
          key.owner(),
          max,
          failure.toString());
    }
  }

  private void forget(Key key) {
    synchronized (waiting) {
      waiting.remove(key);
    }
  }

  private List<Map.Entry<Key, Runnable>> snapshot() {
    synchronized (waiting) {
      return waiting.entrySet().stream().map(Map.Entry::copyOf).toList();
    }
  }

  private void done(Map.Entry<Key, Runnable> entry) {
    synchronized (waiting) {
      waiting.remove(entry.getKey(), entry.getValue());
    }
  }

  private void moveBehindTheRest(Map.Entry<Key, Runnable> entry) {
    synchronized (waiting) {
      if (waiting.remove(entry.getKey(), entry.getValue())) {
        waiting.put(entry.getKey(), entry.getValue());
      }
    }
  }
}
