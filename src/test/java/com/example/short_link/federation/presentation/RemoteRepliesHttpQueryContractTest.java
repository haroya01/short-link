package com.example.short_link.federation.presentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.short_link.federation.application.ActorKeys;
import com.example.short_link.federation.application.FederationHttp;
import com.example.short_link.federation.application.signature.SigningKeys;
import com.example.short_link.federation.application.trends.LatestPosts;
import com.example.short_link.federation.scheduler.RepliesWorker;
import com.example.short_link.testsupport.AccountHttpJourneySupport;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

@TestPropertySource(
    properties = {
      "short-link.federation.latest.pull=true",
      "short-link.federation.latest.hosts=th.example",
      "short-link.federation.latest.backfill-pages=1",
      "short-link.federation.replies.enabled=true",
      "short-link.federation.replies.pause=0s"
    })
class RemoteRepliesHttpQueryContractTest extends AccountHttpJourneySupport {

  private static final ActorKeys.Pem KEYS = new ActorKeys().generate();
  private static final String HOST = "th.example";
  private static final String ELSEWHERE = "other.example";
  private static final URI TIMELINE =
      URI.create("https://" + HOST + "/api/v1/timelines/public?local=true&limit=40");
  private static final URI CONTEXT = URI.create("https://" + HOST + "/api/v1/statuses/501/context");

  @MockitoBean private FederationHttp http;
  @Autowired private LatestPosts latest;
  @Autowired private RepliesWorker worker;
  @Autowired private SigningKeys signingKeys;

  @BeforeEach
  void instanceKey() {
    signingKeys.forInstance();
  }

  private static FederationHttp.Result ok(String body) {
    return new FederationHttp.Result.Ok(
        200, body.getBytes(StandardCharsets.UTF_8), "application/activity+json; charset=utf-8");
  }

  private static String uri(String host, String user, int id) {
    return "https://" + host + "/users/" + user + "/statuses/" + id;
  }

  private static String status(
      int id, String host, String user, Integer answers, int replies, boolean discoverable) {
    Instant at = Instant.now().minus(Duration.ofMinutes(700 - id)).truncatedTo(ChronoUnit.MILLIS);
    return """
        {"id":"%1$d","uri":"https://%4$s/users/%2$s/statuses/%1$d",
         "url":"https://%4$s/@%2$s/%1$d","created_at":"%3$s","visibility":"public",
         "in_reply_to_id":%5$s,"reblog":null,"sensitive":false,"spoiler_text":"",
         "language":"ko","content":"<p>%2$s %1$d</p>","replies_count":%6$d,"reblogs_count":0,
         "favourites_count":0,"media_attachments":[],"card":null,"poll":null,"mentions":[],
         "account":{"acct":"%2$s","display_name":"%2$s","discoverable":%7$s,"noindex":false,
          "note":"","avatar":"https://%4$s/a.png","url":"https://%4$s/@%2$s",
          "uri":"https://%4$s/users/%2$s"}}"""
        .formatted(
            id,
            user,
            at,
            host,
            answers == null ? "null" : "\"" + answers + "\"",
            replies,
            discoverable);
  }

  private String person(String host, String user) {
    String actor = "https://" + host + "/users/" + user;
    return """
        {"@context":["https://www.w3.org/ns/activitystreams","https://w3id.org/security/v1"],
         "id":"%1$s","type":"Person","preferredUsername":"%2$s","inbox":"%1$s/inbox",
         "endpoints":{"sharedInbox":"https://%3$s/inbox"},"url":"https://%3$s/@%2$s",
         "discoverable":true,
         "publicKey":{"id":"%1$s#main-key","owner":"%1$s","publicKeyPem":%4$s}}"""
        .formatted(actor, user, host, json.writeValueAsString(KEYS.publicKey()));
  }

  private JsonNode open(String step, Long noteId) throws Exception {
    return body(call(step, "GET", "/api/v1/public/notes/" + noteId, null, token, 200));
  }

  @Test
  void openingAKeptNoteBringsInItsPublicRepliesAThirdServersOnesAsThatServerGivesThem()
      throws Exception {
    when(http.getJson(eq(TIMELINE), any(), any()))
        .thenReturn(ok("[" + status(501, HOST, "yui", null, 4, true) + "]"));
    for (String user : new String[] {"yui", "aoi", "rin"}) {
      when(http.get(eq(URI.create("https://" + HOST + "/users/" + user)), any()))
          .thenReturn(ok(person(HOST, user)));
    }
    when(http.get(eq(URI.create("https://" + ELSEWHERE + "/users/mio")), any()))
        .thenReturn(ok(person(ELSEWHERE, "mio")));
    when(http.get(eq(URI.create("https://" + HOST + "/users/nobi")), any()))
        .thenReturn(
            ok(
                person(HOST, "nobi")
                    .replace("\"discoverable\":true", "\"summary\":\"<p>#nobot</p>\"")));
    when(http.get(eq(URI.create(uri(ELSEWHERE, "mio", 602))), any(), any()))
        .thenReturn(
            ok(
                """
                {"id":"%1$s","type":"Note","attributedTo":"https://%2$s/users/mio",
                 "to":["https://www.w3.org/ns/activitystreams#Public"],"inReplyTo":"%3$s",
                 "content":"<p>mio 602 as its own server has it</p>","published":"%4$s"}"""
                    .formatted(
                        uri(ELSEWHERE, "mio", 602),
                        ELSEWHERE,
                        uri(HOST, "yui", 501),
                        Instant.now()
                            .minus(Duration.ofMinutes(98))
                            .truncatedTo(ChronoUnit.MILLIS))));
    when(http.getJson(eq(CONTEXT), any(), any()))
        .thenReturn(
            ok(
                "{\"ancestors\":[],\"descendants\":["
                    + status(601, HOST, "aoi", 501, 1, true)
                    + ","
                    + status(602, ELSEWHERE, "mio", 501, 0, true)
                    + ","
                    + status(603, HOST, "rin", 501, 0, false)
                    + ","
                    + status(604, HOST, "aoi", 601, 0, true)
                    + ","
                    + status(605, HOST, "sora", 501, 0, true)
                        .replace(
                            "\"note\":\"\"",
                            "\"note\":\"<a href=\\\"https://th.example/tags/nobot\\\">"
                                + "#<span>nobot</span></a>\"")
                    + ","
                    + status(606, HOST, "kei", 501, 0, true)
                        .replace("\"visibility\":\"public\"", "\"visibility\":\"unlisted\"")
                    + ","
                    + status(607, HOST, "nobi", 501, 0, true)
                    + "]}"));
    assertThat(latest.pull()).isEqualTo(1);
    Long noteId =
        jdbc.queryForObject("SELECT id FROM note WHERE uri = ?", Long.class, uri(HOST, "yui", 501));

    JsonNode first = open("federation-thread-open", noteId);
    assertThat(first.path("replies")).isEmpty();
    assertThat(first.path("note").path("replyCount").asLong()).isEqualTo(4);

    captureBackgroundWork(
        "federation-replies-ask", () -> assertThat(worker.processNext()).isTrue());
    assertThat(
            jdbc.queryForList(
                "SELECT n.uri FROM federation_relayed_note r JOIN note n ON n.id = r.note_id"
                    + " WHERE r.thread_note_id = ? ORDER BY n.id",
                String.class,
                noteId))
        .containsExactly(
            uri(HOST, "aoi", 601),
            uri(ELSEWHERE, "mio", 602),
            uri(HOST, "rin", 603),
            uri(HOST, "aoi", 604));
    assertThat(
            jdbc.queryForObject(
                "SELECT body FROM note WHERE uri = ?", String.class, uri(ELSEWHERE, "mio", 602)))
        .isEqualTo("mio 602 as its own server has it");
    assertThat(
            count(
                "SELECT COUNT(*) FROM note WHERE uri IN (?, ?)",
                uri(HOST, "sora", 605),
                uri(HOST, "kei", 606)))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM note WHERE uri = ?", uri(HOST, "nobi", 607))).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT no_bot FROM federation_remote_actor WHERE actor_uri = ?",
                Boolean.class,
                "https://" + HOST + "/users/nobi"))
        .isTrue();
    assertThat(
            count(
                "SELECT COUNT(*) FROM federation_remote_actor WHERE actor_uri IN (?, ?)",
                "https://" + HOST + "/users/sora",
                "https://" + HOST + "/users/kei"))
        .isZero();

    JsonNode second = open("federation-thread-open-answered", noteId);
    assertThat(second.path("replies")).hasSize(3);
    assertThat(second.path("replies").get(1).path("body").asString())
        .isEqualTo("mio 602 as its own server has it");
    assertThat(second.path("replies").get(1).path("author").path("username").asString())
        .isEqualTo("mio@" + ELSEWHERE);
    JsonNode answer = second.path("replies").get(0);
    assertThat(answer.path("body").asString()).isEqualTo("aoi 601");
    assertThat(answer.path("author").path("username").asString()).isEqualTo("aoi@" + HOST);
    assertThat(answer.path("inReplyToId").asLong()).isEqualTo(noteId);
    assertThat(answer.path("replyCount").asLong()).isEqualTo(1);
    assertThat(second.path("note").path("replyCount").asLong()).isEqualTo(4);
    assertThat(worker.processNext()).isFalse();
    verify(http, times(1)).getJson(eq(CONTEXT), any(), any());

    Long answerId = answer.path("id").asLong();
    JsonNode liked =
        body(
            call(
                "federation-thread-answer-like",
                "PUT",
                "/api/v1/notes/" + answerId + "/like",
                null,
                token,
                200));
    assertThat(liked.path("likeCount").asLong()).isEqualTo(1);
    call(
        "federation-thread-answer-report",
        "POST",
        "/api/v1/public/abuse-reports",
        Map.of(
            "subjectType", "NOTE",
            "subjectId", answerId,
            "reasonCode", "SPAM",
            "detail", "광고 계정",
            "forward", true),
        token,
        202);
    assertThat(
            count(
                "SELECT COUNT(*) FROM federation_delivery WHERE inbox = ?"
                    + " AND (activity_id LIKE '%#flags/%' OR activity_id LIKE '%#likes/%')",
                "https://" + HOST + "/inbox"))
        .isEqualTo(2);
  }
}
