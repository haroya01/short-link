package com.example.short_link.federation.scheduler;

import com.example.short_link.federation.application.trends.RemoteReplies;
import com.example.short_link.federation.application.trends.RepliesProperties;
import com.example.short_link.federation.application.trends.RepliesQueue;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class RepliesWorker implements SmartLifecycle {

  private static final Duration WAIT = Duration.ofSeconds(5);

  private final RepliesQueue queue;
  private final RemoteReplies replies;
  private final RepliesProperties props;
  private final boolean scheduling;

  private volatile boolean running;
  private volatile Thread thread;

  public RepliesWorker(
      RepliesQueue queue,
      RemoteReplies replies,
      RepliesProperties props,
      @Value("${short-link.scheduling.enabled:true}") boolean scheduling) {
    this.queue = queue;
    this.replies = replies;
    this.props = props;
    this.scheduling = scheduling;
  }

  @Override
  public void start() {
    running = true;
    if (props.enabled() && scheduling) {
      thread =
          Thread.ofPlatform()
              .name("kurl-replies")
              .daemon()
              .priority(Thread.MIN_PRIORITY)
              .start(this::work);
    }
  }

  @Override
  public void stop() {
    running = false;
    Thread working = thread;
    if (working != null) {
      working.interrupt();
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  public boolean processNext() {
    Long noteId = queue.poll();
    if (noteId == null) {
      return false;
    }
    replies.ask(noteId);
    return true;
  }

  private void work() {
    while (running) {
      try {
        Long noteId = queue.next(WAIT);
        if (noteId != null) {
          log.info("federation replies note={} outcome={}", noteId, replies.ask(noteId));
        }
      } catch (InterruptedException stopping) {
        Thread.currentThread().interrupt();
        return;
      } catch (RuntimeException failed) {
        log.warn("federation replies step failed reason={}", failed.toString());
      }
    }
  }
}
