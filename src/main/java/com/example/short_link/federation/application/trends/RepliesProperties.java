package com.example.short_link.federation.application.trends;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "short-link.federation.replies")
public record RepliesProperties(
    boolean enabled,
    int perDay,
    int perThread,
    int authorsPerDay,
    int confirmsPerDay,
    Duration cooldown,
    Duration pause,
    Duration patience,
    int queue) {

  public RepliesProperties {
    perDay = perDay <= 0 ? 300 : perDay;
    perThread = perThread <= 0 ? 20 : perThread;
    authorsPerDay = authorsPerDay <= 0 ? 500 : authorsPerDay;
    confirmsPerDay = confirmsPerDay <= 0 ? 1_000 : confirmsPerDay;
    cooldown = cooldown == null || cooldown.isNegative() ? Duration.ofHours(6) : cooldown;
    pause = pause == null || pause.isNegative() ? Duration.ofSeconds(1) : pause;
    patience = patience == null ? Duration.ofSeconds(5) : patience;
    queue = queue <= 0 ? 100 : queue;
  }
}
