package com.example.short_link.federation.application.trends;

import static com.example.short_link.federation.application.ActivityStreams.MAX_URI;
import static com.example.short_link.federation.application.ActivityStreams.idOf;
import static com.example.short_link.federation.application.ActivityStreams.idsOf;

import com.example.short_link.federation.application.FederationHttp;
import com.example.short_link.federation.application.RemoteActorParser;
import com.example.short_link.federation.application.RemoteNoteParser;
import com.example.short_link.federation.application.signature.SigningKeys;
import com.example.short_link.federation.domain.repository.FederationDomainBlockRepository;
import java.net.URI;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Component
@RequiredArgsConstructor
class ReplyConfirmation {

  private final RepliesProperties props;
  private final RepliesBudget budget;
  private final FederationHttp http;
  private final SigningKeys signingKeys;
  private final FederationDomainBlockRepository serverBlocks;
  private final RemoteNoteParser parser;
  private final JsonMapper json;

  record Confirmed(RemoteNoteParser.Parsed note, String actorUri) {}

  Optional<Confirmed> confirmed(String uri) {
    String host = address(uri);
    if (host == null || !askable(host)) {
      return Optional.empty();
    }
    budget.pause();
    FederationHttp.Result result =
        http.get(URI.create(uri), signingKeys.forInstance(), props.patience());
    if (result instanceof FederationHttp.Result.Failed failed
        && (failed.status() == 429 || failed.deniedAccess())) {
      log.info("federation replies resting host={} wait={}", host, budget.rest(host));
      return Optional.empty();
    }
    if (!(result instanceof FederationHttp.Result.Ok ok) || !ok.activityStreams()) {
      return Optional.empty();
    }
    budget.answered(host);
    return read(ok.body(), host);
  }

  private boolean askable(String host) {
    return !budget.resting(host) && serverBlocks.severityFor(host).isEmpty() && budget.confirm();
  }

  private Optional<Confirmed> read(byte[] body, String host) {
    JsonNode post;
    try {
      post = json.readTree(body);
    } catch (JacksonException malformed) {
      return Optional.empty();
    }
    String actorUri =
        idsOf(post.get("attributedTo")).stream()
            .filter(author -> host.equals(RemoteActorParser.host(author)))
            .findFirst()
            .orElse(null);
    if (RemoteNoteParser.kindOf(post).isEmpty()
        || actorUri == null
        || !host.equals(address(idOf(post)))) {
      return Optional.empty();
    }
    RemoteNoteParser.Parsed note = parser.parse(post, post);
    boolean ours = !note.addressedPublicIds().isEmpty();
    return note.visibility().listed() && note.publishedAt() != null && !ours
        ? Optional.of(new Confirmed(note, actorUri))
        : Optional.empty();
  }

  private static String address(String uri) {
    return uri != null && uri.startsWith("https://") && uri.length() <= MAX_URI
        ? RemoteActorParser.host(uri)
        : null;
  }
}
