package com.example.short_link.federation.application.trends;

import static com.example.short_link.federation.application.ActivityStreams.text;

import com.example.short_link.common.note.RemoteNotes;
import com.example.short_link.federation.application.FederationUrls;
import com.example.short_link.federation.application.RemoteActorParser;
import com.example.short_link.federation.application.RemoteActorResolver;
import com.example.short_link.federation.application.RemoteNoteIntake;
import com.example.short_link.federation.application.RemoteNoteParser;
import com.example.short_link.federation.domain.RemoteActorEntity;
import com.example.short_link.federation.domain.repository.FederationRelayedNoteRepository;
import com.example.short_link.federation.domain.repository.RemoteActorRepository;
import com.example.short_link.federation.domain.repository.RemoteNoteReachRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
class ThreadReplies {

  static final int MASTODON_LISTS_AT_MOST = 60;

  private final RepliesProperties props;
  private final RepliesBudget budget;
  private final FederationRelayedNoteRepository relayed;
  private final RemoteNotes remoteNotes;
  private final RemoteNoteIntake intake;
  private final RemoteActorRepository actors;
  private final RemoteActorResolver resolver;
  private final TrendingStatusReader reader;
  private final FederationUrls urls;
  private final TransactionTemplate transaction;
  private final JsonMapper json;
  private final Clock clock;

  static boolean accepts(JsonNode status, String origin) {
    JsonNode account = status.path("account");
    return "public".equals(text(status.get("visibility")))
        && origin.equals(host(text(status.get("uri"))))
        && origin.equals(host(text(account.get("uri"))))
        && TrendingStatusReader.consents(account);
  }

  OptionalInt keep(RemoteNoteReachRepository.Thread thread, byte[] context) {
    JsonNode descendants;
    try {
      descendants = json.readTree(context).path("descendants");
    } catch (JacksonException malformed) {
      return OptionalInt.empty();
    }
    return descendants.isArray() ? OptionalInt.of(keep(thread, descendants)) : OptionalInt.empty();
  }

  private int keep(RemoteNoteReachRepository.Thread thread, JsonNode descendants) {
    Map<String, String> uris = new HashMap<>();
    uris.put(thread.statusId(), thread.uri());
    List<JsonNode> answers = new ArrayList<>();
    for (JsonNode status : descendants) {
      String uri = text(status.get("uri"));
      String id = text(status.get("id"));
      if (uri == null || id == null) {
        continue;
      }
      uris.put(id, uri);
      if (accepts(status, thread.host()) && !PublicStatuses.namesUs(status, urls)) {
        answers.add(status);
      }
    }
    int kept = keepOldest(thread, answers, uris);
    if (descendants.size() < MASTODON_LISTS_AT_MOST) {
      dropUnlisted(thread.noteId(), Set.copyOf(uris.values()));
    }
    return kept;
  }

  private int keepOldest(
      RemoteNoteReachRepository.Thread thread, List<JsonNode> answers, Map<String, String> uris) {
    answers.sort(
        Comparator.comparing(
            PublicStatuses::createdAt, Comparator.nullsLast(Comparator.naturalOrder())));
    int kept = 0;
    for (JsonNode status : answers.subList(0, Math.min(answers.size(), props.perThread()))) {
      String parent = uris.get(text(status.get("in_reply_to_id")));
      if (parent != null && keepOne(thread, status, parent)) {
        kept++;
      }
    }
    return kept;
  }

  private boolean keepOne(RemoteNoteReachRepository.Thread thread, JsonNode status, String parent) {
    if (remoteNotes.exists(text(status.get("uri"))) || !remoteNotes.exists(parent)) {
      return false;
    }
    Optional<RemoteNoteParser.Parsed> note = reader.answer(status, parent);
    Optional<RemoteActorEntity> author =
        note.flatMap(parsed -> author(text(status.path("account").get("uri")), thread.host()));
    if (author.isEmpty()) {
      return false;
    }
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Optional<Long> kept =
        transaction.execute(
            tx ->
                intake
                    .answering(author.get(), note.get())
                    .map(
                        noteId -> {
                          relayed.markAnswer(noteId, thread.noteId(), now);
                          return noteId;
                        }));
    return kept != null && kept.isPresent();
  }

  private Optional<RemoteActorEntity> author(String actorUri, String origin) {
    Optional<RemoteActorEntity> known = actors.findByActorUri(actorUri);
    if (known.isEmpty()) {
      if (!budget.author()) {
        return Optional.empty();
      }
      budget.pause();
      known = resolver.byActorUri(actorUri);
    }
    return known.filter(actor -> !actor.onSuspendedServer() && origin.equals(actor.getDomain()));
  }

  private void dropUnlisted(Long threadNoteId, Set<String> listed) {
    for (Long noteId : relayed.answersOf(threadNoteId)) {
      remoteNotes
          .target(noteId)
          .filter(kept -> !listed.contains(kept.uri()))
          .ifPresent(gone -> remoteNotes.retract(gone.remoteActorId(), noteId, gone.uri()));
    }
  }

  private static String host(String uri) {
    return uri == null ? null : RemoteActorParser.host(uri);
  }
}
