package com.example.short_link.federation.application.trends;

import com.example.short_link.federation.application.FederationHttp;
import com.example.short_link.federation.application.signature.SigningKeys;
import com.example.short_link.federation.domain.repository.FederationDomainBlockRepository;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.util.OptionalInt;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class RemoteReplies {

  private final RepliesProperties props;
  private final RepliesBudget budget;
  private final RemoteNoteReachRepository reach;
  private final ThreadReplies replies;
  private final FederationHttp http;
  private final SigningKeys signingKeys;
  private final FederationDomainBlockRepository serverBlocks;
  private final MeterRegistry meters;
  private final Clock clock;
  private final HostRest rests;

  public RemoteReplies(
      RepliesProperties props,
      RepliesBudget budget,
      RemoteNoteReachRepository reach,
      ThreadReplies replies,
      FederationHttp http,
      SigningKeys signingKeys,
      FederationDomainBlockRepository serverBlocks,
      MeterRegistry meters,
      Clock clock) {
    this.props = props;
    this.budget = budget;
    this.reach = reach;
    this.replies = replies;
    this.http = http;
    this.signingKeys = signingKeys;
    this.serverBlocks = serverBlocks;
    this.meters = meters;
    this.clock = clock;
    this.rests = new HostRest(clock);
  }

  public String ask(Long noteId) {
    String outcome = outcome(noteId);
    meters.counter("federation_replies", "result", outcome).increment();
    return outcome;
  }

  private String outcome(Long noteId) {
    if (!props.enabled()) {
      return "off";
    }
    return reach.threadWithMoreReplies(noteId).map(this::asked).orElse("nothing-more");
  }

  private String asked(RemoteNoteReachRepository.Thread thread) {
    String host = thread.host();
    if (rests.resting(host, clock.instant())) {
      return "resting";
    }
    if (serverBlocks.severityFor(host).isPresent()) {
      return "blocked";
    }
    if (!budget.thread()) {
      return "capped";
    }
    budget.pause();
    meters.counter("federation_replies_requests", "host", host).increment();
    return answered(
        thread,
        http.getJson(
            URI.create("https://" + host + "/api/v1/statuses/" + thread.statusId() + "/context"),
            signingKeys.forInstance(),
            props.patience()));
  }

  private String answered(RemoteNoteReachRepository.Thread thread, FederationHttp.Result result) {
    String host = thread.host();
    if (result instanceof FederationHttp.Result.Failed failed
        && (failed.status() == 429 || failed.deniedAccess())) {
      log.info("federation replies resting host={} wait={}", host, rests.rest(host));
      return "limited";
    }
    if (!(result instanceof FederationHttp.Result.Ok ok)) {
      log.info("federation replies unanswered host={} outcome={}", host, result);
      return "unanswered";
    }
    OptionalInt kept = replies.keep(thread, ok.body());
    if (kept.isEmpty()) {
      return "malformed";
    }
    rests.answered(host);
    meters.counter("federation_replies_kept").increment(kept.getAsInt());
    return kept.getAsInt() > 0 ? "kept" : "none-kept";
  }
}
