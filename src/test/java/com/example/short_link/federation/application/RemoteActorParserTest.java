package com.example.short_link.federation.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.common.federation.CustomEmoji;
import java.net.URI;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class RemoteActorParserTest {

  private final JsonMapper json = JsonMapper.builder().build();

  private JsonNode read(String body) {
    return json.readTree(body);
  }

  @Test
  void readsAMastodonActor() {
    var actor =
        RemoteActorParser.parse(
                read(RemoteActorFixtures.MASTODON),
                URI.create("https://mastodon.example/users/alice"),
                "https://mastodon.example/users/alice#main-key")
            .orElseThrow();

    assertThat(RemoteActorFixtures.pemIsValid()).isTrue();
    assertThat(actor.actorUri()).isEqualTo("https://mastodon.example/users/alice");
    assertThat(actor.keyId()).isEqualTo("https://mastodon.example/users/alice#main-key");
    assertThat(actor.inbox()).isEqualTo("https://mastodon.example/users/alice/inbox");
    assertThat(actor.sharedInbox()).isEqualTo("https://mastodon.example/inbox");
    assertThat(actor.username()).isEqualTo("alice");
    assertThat(actor.domain()).isEqualTo("mastodon.example");
    assertThat(actor.profileUrl()).isEqualTo("https://mastodon.example/@alice");
    assertThat(actor.displayName()).isEqualTo("Alice");
    assertThat(actor.avatarUrl()).isEqualTo("https://files.mastodon.example/a.png");
  }

  @Test
  void anAccountIsInSuggestionsAndSearchOnlyWhenItsDocumentSaysTrue() {
    ObjectNode document = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    URI from = URI.create("https://mastodon.example/users/alice");
    String key = "https://mastodon.example/users/alice#main-key";

    var silent = RemoteActorParser.parse(document, from, key).orElseThrow();
    assertThat(silent.discoverable()).isFalse();
    assertThat(silent.indexable()).isFalse();

    document.put("discoverable", true);
    document.put("indexable", true);
    var open = RemoteActorParser.parse(document, from, key).orElseThrow();
    assertThat(open.discoverable()).isTrue();
    assertThat(open.indexable()).isTrue();

    document.put("discoverable", "true");
    document.put("indexable", false);
    var unclear = RemoteActorParser.parse(document, from, key).orElseThrow();
    assertThat(unclear.discoverable()).isFalse();
    assertThat(unclear.indexable()).isFalse();
  }

  @Test
  void anAccountSaysNoBotInItsProfileTextOrAsAHashtagOfIt() {
    URI alice = URI.create("https://mastodon.example/users/alice");
    ObjectNode plain = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    ObjectNode written = plain.deepCopy();
    written.put("summary", "<p>cats only. #NoBot please</p>");
    ObjectNode linked = plain.deepCopy();
    linked.put(
        "summary",
        "<p><a href=\"https://mastodon.example/tags/nobot\" class=\"mention hashtag\">"
            + "#<span>nobot</span></a></p>");
    ObjectNode tagged = plain.deepCopy();
    tagged.putArray("tag").addObject().put("type", "Hashtag").put("name", "#NoBot");
    ObjectNode otherwise = plain.deepCopy();
    otherwise.put("summary", "<p>#nobots welcome, #robot too</p>");
    otherwise.putArray("tag").addObject().put("type", "Emoji").put("name", "#nobot");

    assertThat(RemoteActorParser.parse(plain, alice, null).orElseThrow().noBot()).isFalse();
    assertThat(RemoteActorParser.parse(written, alice, null).orElseThrow().noBot()).isTrue();
    assertThat(RemoteActorParser.parse(linked, alice, null).orElseThrow().noBot()).isTrue();
    assertThat(RemoteActorParser.parse(tagged, alice, null).orElseThrow().noBot()).isTrue();
    assertThat(RemoteActorParser.parse(otherwise, alice, null).orElseThrow().noBot()).isFalse();
    assertThat(RemoteActorParser.saysNoBot(null)).isFalse();
  }

  @Test
  void theEmojisInAnAccountsNameComeFromItsEmojiTags() {
    ObjectNode document = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    URI from = URI.create("https://mastodon.example/users/alice");
    String key = "https://mastodon.example/users/alice#main-key";
    assertThat(RemoteActorParser.parse(document, from, key).orElseThrow().emojis()).isEmpty();

    document.put("name", "Alice :verified:");
    document.set(
        "tag",
        read(
            """
            [{"type":"Emoji","name":":verified:",
              "icon":{"type":"Image","url":"https://files.mastodon.example/emoji/verified.png"}},
             {"type":"Emoji","name":":insecure:","icon":{"url":"http://files.mastodon.example/i.png"}},
             {"type":"Hashtag","name":"#cats"}]"""));

    assertThat(RemoteActorParser.parse(document, from, key).orElseThrow().emojis())
        .containsExactly(
            new CustomEmoji("verified", "https://files.mastodon.example/emoji/verified.png"));
  }

  @Test
  void aGoToSocialKeyStubIsNotAnActorButNamesItsOwner() {
    JsonNode stub = read(RemoteActorFixtures.GOTOSOCIAL_KEY_STUB);
    String keyId = "https://gts.example/users/bob/main-key";

    assertThat(RemoteActorParser.parse(stub, URI.create(keyId), keyId)).isEmpty();
    assertThat(RemoteActorParser.keyOwner(stub, keyId)).contains("https://gts.example/users/bob");

    var actor =
        RemoteActorParser.parse(
                read(RemoteActorFixtures.GOTOSOCIAL_ACTOR),
                URI.create("https://gts.example/users/bob"),
                keyId)
            .orElseThrow();
    assertThat(actor.sharedInbox()).isNull();
    assertThat(actor.avatarUrl()).isEqualTo("https://gts.example/media/b.png");
  }

  @Test
  void refusesAnActorThatSpeaksForAnotherHost() {
    URI from = URI.create("https://mastodon.example/users/alice");
    String keyId = "https://mastodon.example/users/alice#main-key";

    ObjectNode otherId = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    otherId.put("id", "https://evil.example/users/alice");
    assertThat(RemoteActorParser.parse(otherId, from, keyId)).isEmpty();

    ObjectNode otherInbox = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    otherInbox.put("inbox", "https://evil.example/inbox");
    assertThat(RemoteActorParser.parse(otherInbox, from, keyId)).isEmpty();

    ObjectNode otherOwner = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    ((ObjectNode) otherOwner.get("publicKey")).put("owner", "https://mastodon.example/users/eve");
    assertThat(RemoteActorParser.parse(otherOwner, from, keyId)).isEmpty();

    ObjectNode badPem = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    ((ObjectNode) badPem.get("publicKey")).put("publicKeyPem", "nope");
    assertThat(RemoteActorParser.parse(badPem, from, keyId)).isEmpty();

    ObjectNode foreignShared = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    ((ObjectNode) foreignShared.get("endpoints")).put("sharedInbox", "https://evil.example/inbox");
    assertThat(RemoteActorParser.parse(foreignShared, from, keyId).orElseThrow().sharedInbox())
        .isNull();

    assertThat(
            RemoteActorParser.parse(
                read(RemoteActorFixtures.MASTODON), from, "https://mastodon.example/other#key"))
        .isEmpty();
  }

  @Test
  void refusesADocumentOnTheSameHostThatIsNotTheActorItNames() {
    String keyId = "https://mastodon.example/users/alice#main-key";
    JsonNode alice = read(RemoteActorFixtures.MASTODON);

    assertThat(
            RemoteActorParser.parse(
                alice, URI.create("https://mastodon.example/system/media/a.json"), keyId))
        .isEmpty();
    assertThat(RemoteActorParser.parse(alice, URI.create("https://mastodon.example/@alice"), keyId))
        .isEmpty();
    assertThat(
            RemoteActorParser.parse(
                alice, URI.create("https://mastodon.example/users/alice/"), keyId))
        .isEmpty();
    assertThat(
            RemoteActorParser.parse(
                alice, URI.create("https://mastodon.example/users/alice#main-key"), keyId))
        .isPresent();
  }

  @Test
  void refusesNonActorsAndBrokenDocuments() {
    URI from = URI.create("https://mastodon.example/users/alice");
    ObjectNode note = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    note.put("type", "Note");
    assertThat(RemoteActorParser.parse(note, from, null)).isEmpty();
    assertThat(RemoteActorParser.parse(read("{}"), from, null)).isEmpty();
    assertThat(
            RemoteActorParser.parse(read("{\"id\":1,\"inbox\":2,\"type\":\"Person\"}"), from, null))
        .isEmpty();
    assertThat(RemoteActorParser.keyOwner(read("{}"), "k")).isEmpty();
    assertThat(RemoteActorParser.host("ftp://x.example/a")).isNull();
    assertThat(RemoteActorParser.host("::not a uri")).isNull();
  }

  @Test
  void aKeyDocumentNamesItsOwnerAndArraysOfKeysPickTheRequestedOne() {
    JsonNode keyDoc =
        read(
            "{\"type\":\"Key\",\"id\":\"https://x.example/k\",\"owner\":\"https://x.example/u\",\"publicKeyPem\":\"p\"}");
    assertThat(RemoteActorParser.keyOwner(keyDoc, "https://x.example/k"))
        .contains("https://x.example/u");

    ObjectNode twoKeys = (ObjectNode) read(RemoteActorFixtures.MASTODON);
    var first = twoKeys.get("publicKey").deepCopy();
    ((ObjectNode) first).put("id", "https://mastodon.example/users/alice#old-key");
    twoKeys
        .putArray("publicKey")
        .add(first)
        .add(read(RemoteActorFixtures.MASTODON).get("publicKey"));
    var actor =
        RemoteActorParser.parse(
                twoKeys,
                URI.create("https://mastodon.example/users/alice"),
                "https://mastodon.example/users/alice#main-key")
            .orElseThrow();
    assertThat(actor.keyId()).isEqualTo("https://mastodon.example/users/alice#main-key");
    assertThat(
            RemoteActorParser.parse(
                twoKeys,
                URI.create("https://mastodon.example/users/alice"),
                "https://mastodon.example/users/alice#missing"))
        .isEmpty();
  }
}
