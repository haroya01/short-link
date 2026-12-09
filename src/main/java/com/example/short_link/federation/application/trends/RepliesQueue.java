package com.example.short_link.federation.application.trends;

import com.example.short_link.common.federation.RemoteThreads;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class RepliesQueue implements RemoteThreads {

  static final int REMEMBERED = 5_000;

  private final RepliesProperties props;
  private final Clock clock;
  private final BlockingQueue<Long> queue;
  private final Map<Long, Instant> queuedAt = new ConcurrentHashMap<>();

  public RepliesQueue(RepliesProperties props, Clock clock) {
    this.props = props;
    this.clock = clock;
    this.queue = new ArrayBlockingQueue<>(props.queue());
  }

  @Override
  public void opened(Long noteId) {
    if (!props.enabled()) {
      return;
    }
    Instant now = clock.instant();
    Instant before = queuedAt.get(noteId);
    if (before != null && before.plus(props.cooldown()).isAfter(now)) {
      return;
    }
    if (queuedAt.size() >= REMEMBERED) {
      queuedAt.clear();
    }
    if (queue.offer(noteId)) {
      queuedAt.put(noteId, now);
    }
  }

  public Long poll() {
    return queue.poll();
  }

  public Long next(Duration wait) throws InterruptedException {
    return queue.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
  }
}
