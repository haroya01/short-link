package com.example.short_link.post.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.short_link.note.application.write.NoteComposer;
import com.example.short_link.note.application.write.NoteDrafts;
import com.example.short_link.note.application.write.NoteScheduleService;
import com.example.short_link.post.application.access.PostViewer;
import com.example.short_link.post.application.read.PublicFeedItem;
import com.example.short_link.post.application.read.PublicFeedQuery;
import com.example.short_link.post.application.read.PublicFeedQueryService;
import com.example.short_link.post.collection.application.write.CollectionCommandService;
import com.example.short_link.post.collection.application.write.ConnectBlockCommand;
import com.example.short_link.post.collection.application.write.CreateCollectionCommand;
import com.example.short_link.post.collection.application.write.EditCollectionCommand;
import com.example.short_link.post.collection.domain.CollectionEntity;
import com.example.short_link.post.collection.domain.CollectionVisibility;
import com.example.short_link.post.collection.domain.ConnectionBlockType;
import com.example.short_link.post.collection.domain.repository.CollectionRepository;
import com.example.short_link.post.domain.PostBlockType;
import com.example.short_link.post.domain.PostEntity;
import com.example.short_link.post.domain.repository.PostRepository;
import com.example.short_link.user.application.JwtTokenService;
import com.example.short_link.user.application.write.UserDeletionService;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import com.example.short_link.user.exception.UserErrorCode;
import com.example.short_link.user.exception.UserException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("integration")
class PublishRequiresUsernameIntegrationTest {
  private static final String LONG_BODY = "본문 문장이 충분히 길어서 발견 피드의 최소 길이를 넘는다. ".repeat(6);

  @Autowired private UserRepository users;
  @Autowired private PostRepository posts;
  @Autowired private CollectionRepository collectionRows;
  @Autowired private UserDeletionService userDeletion;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private CreatePostUseCase createPost;
  @Autowired private ReplacePostBlocksUseCase replaceBlocks;
  @Autowired private UpdatePostMetadataUseCase updateMetadata;
  @Autowired private PublishPostUseCase publishPost;
  @Autowired private SchedulePostUseCase schedulePost;
  @Autowired private RepublishPostUseCase republishPost;
  @Autowired private PublishScheduledPostUseCase publishScheduledPost;
  @Autowired private CreateCommentUseCase createComment;
  @Autowired private CreateHighlightUseCase createHighlight;
  @Autowired private CreateHighlightReplyUseCase createHighlightReply;
  @Autowired private LikePostUseCase likePost;
  @Autowired private CollectionCommandService collections;
  @Autowired private NoteComposer composer;
  @Autowired private NoteScheduleService noteSchedules;
  @Autowired private PublicFeedQueryService feed;
  @Autowired private MockMvc mvc;
  @Autowired private JwtTokenService jwt;

  private TransactionTemplate transactions;
  private String unique;
  private String tag;
  private Long hostId;
  private Long hostPostId;
  private Long hostHighlightId;
  private Long hostNoteId;
  private Long writerId;

  @BeforeEach
  void aHostWithAPublishedPostAndAWriterWithoutAUsername() {
    transactions = new TransactionTemplate(transactionManager);
    unique = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    tag = "nameless-" + unique;
    hostId =
        transactions.execute(
            status -> {
              UserEntity host = new UserEntity("host-" + unique + "@x.com", "google", "h" + unique);
              host.claimUsername("host" + unique);
              return users.save(host).getId();
            });
    writerId =
        transactions.execute(
            status ->
                users
                    .save(new UserEntity("writer-" + unique + "@x.com", "google", "w" + unique))
                    .getId());
    hostPostId = draft(hostId, "host-post");
    replaceBlocks.execute(body(hostId, hostPostId));
    publishPost.execute(new PublishPostCommand(hostId, hostPostId));
    hostHighlightId = highlight(hostId);
    hostNoteId = composer.create(hostId, NoteDrafts.draft("host note").build()).id();
  }

  @AfterEach
  void eraseBothAccounts() {
    userDeletion.hardDelete(writerId);
    userDeletion.hardDelete(hostId);
  }

  @ParameterizedTest
  @EnumSource(PublicWrite.class)
  void anAccountWithoutAUsernameIsRefusedEveryWriteThatShowsItsAuthor(PublicWrite write) {
    Long target = prepare(write);
    Map<String, Object> before = rowsOf(writerId);

    assertThatThrownBy(() -> run(write, writerId, target))
        .isInstanceOfSatisfying(
            UserException.class,
            e -> assertThat(e.errorCode()).isEqualTo(UserErrorCode.USERNAME_REQUIRED));

    assertThat(rowsOf(writerId)).isEqualTo(before);
  }

  @ParameterizedTest
  @EnumSource(PublicWrite.class)
  void theSameWriteGoesThroughOnceTheAccountHasAUsername(PublicWrite write) {
    Long target = prepare(write);
    Map<String, Object> before = rowsOf(writerId);
    claimUsername();

    assertThatCode(() -> run(write, writerId, target)).doesNotThrowAnyException();

    assertThat(rowsOf(writerId)).isNotEqualTo(before);
  }

  @Test
  void anAccountWithoutAUsernameStillDraftsKeepsToItselfAndReacts() {
    Long draft =
        createPost.execute(new CreatePostCommand(writerId, "draft-" + unique, "", "ko")).id();
    replaceBlocks.execute(body(writerId, draft));
    updateMetadata.execute(
        new UpdatePostMetadataCommand(
            writerId,
            draft,
            "Still a draft",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            false));
    collections.create(
        new CreateCollectionCommand(
            writerId, "혼자 보는 것", null, CollectionVisibility.PRIVATE, false));
    Long unlisted =
        collections
            .create(
                new CreateCollectionCommand(
                    writerId, "링크로만", null, CollectionVisibility.UNLISTED, false))
            .getId();
    collections.connect(
        new ConnectBlockCommand(writerId, unlisted, ConnectionBlockType.POST, hostPostId, null));
    likePost.like(PostViewer.of(writerId), hostPostId);

    PostEntity stored = posts.findById(draft).orElseThrow();
    assertThat(stored.isDraft()).isTrue();
    assertThat(stored.getTitle()).isEqualTo("Still a draft");
    assertThat(count("collection", "owner_id", writerId)).isEqualTo(2);
    assertThat(count("post_like", "user_id", writerId)).isEqualTo(1);
  }

  @Test
  void theScheduledJobReturnsAScheduleToDraftWhileItsAuthorHasNoUsername() {
    Long postId = prepare(PublicWrite.POST_PUBLISH);
    transactions.executeWithoutResult(
        status -> {
          PostEntity post = posts.findById(postId).orElseThrow();
          post.schedule(Instant.now().plusSeconds(3600));
          posts.save(post);
        });
    Instant due = Instant.now().plusSeconds(7200);

    assertThat(publishScheduledPost.execute(postId, due)).isFalse();

    PostEntity withheld = posts.findById(postId).orElseThrow();
    assertThat(withheld.isDraft()).isTrue();
    assertThat(withheld.getScheduledAt()).isNull();
    assertThat(withheld.getPublishedAt()).isNull();
    assertThat(posts.findScheduledDueIds(due)).doesNotContain(postId);

    claimUsername();
    schedulePost.execute(
        new SchedulePostCommand(writerId, postId, Instant.now().plusSeconds(3600)));

    assertThat(publishScheduledPost.execute(postId, due)).isTrue();
    assertThat(posts.findById(postId).orElseThrow().isPublished()).isTrue();
  }

  @Test
  void thePublicFeedCarriesAPostOnlyFromAnAuthorWhoHasAUsername() {
    Long postId = prepare(PublicWrite.POST_PUBLISH);
    replaceBlocks.execute(body(writerId, postId));

    assertThatThrownBy(() -> publishPost.execute(new PublishPostCommand(writerId, postId)))
        .isInstanceOf(UserException.class);
    assertThat(taggedFeed()).extracting(PublicFeedItem::id).containsExactly(hostPostId);

    claimUsername();
    publishPost.execute(new PublishPostCommand(writerId, postId));

    assertThat(taggedFeed())
        .extracting(PublicFeedItem::id)
        .containsExactlyInAnyOrder(hostPostId, postId);
    assertThat(taggedFeed())
        .extracting(item -> item.author().username())
        .containsExactlyInAnyOrder("host" + unique, "writer" + unique);
  }

  @Test
  void theRefusalReachesTheClientAsAConflictWithItsOwnCode() throws Exception {
    Long postId = prepare(PublicWrite.POST_PUBLISH);
    String bearer = "Bearer " + jwt.createAccessToken(writerId, "USER");

    mvc.perform(post("/api/v1/posts/" + postId + "/publish").header("Authorization", bearer))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USERNAME_REQUIRED"))
        .andExpect(jsonPath("$.detail").value("a username is required to publish"));
    mvc.perform(
            post("/api/v1/notes")
                .header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"a note\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USERNAME_REQUIRED"));
    mvc.perform(
            post("/api/v1/posts/" + hostPostId + "/comments")
                .header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"a comment\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USERNAME_REQUIRED"));
  }

  enum PublicWrite {
    POST_PUBLISH,
    POST_SCHEDULE,
    POST_REPUBLISH,
    NOTE,
    NOTE_THREAD,
    NOTE_REPLY,
    NOTE_SCHEDULE,
    COMMENT,
    HIGHLIGHT,
    HIGHLIGHT_REPLY,
    PUBLIC_COLLECTION,
    COLLECTION_MADE_PUBLIC,
    PUBLIC_COLLECTION_GROWN
  }

  private Long prepare(PublicWrite write) {
    return switch (write) {
      case POST_PUBLISH, POST_SCHEDULE -> draft(writerId, "writer-post");
      case POST_REPUBLISH -> {
        Long postId = draft(writerId, "writer-post");
        transactions.executeWithoutResult(
            status -> {
              PostEntity post = posts.findById(postId).orElseThrow();
              post.publish();
              post.unpublish();
              posts.save(post);
            });
        yield postId;
      }
      case COLLECTION_MADE_PUBLIC -> collection(CollectionVisibility.PRIVATE);
      case PUBLIC_COLLECTION_GROWN -> collection(CollectionVisibility.PUBLIC);
      default -> null;
    };
  }

  private void run(PublicWrite write, Long userId, Long target) {
    PostViewer reader = PostViewer.of(userId);
    Instant later = Instant.now().plusSeconds(3600);
    switch (write) {
      case POST_PUBLISH -> publishPost.execute(new PublishPostCommand(userId, target));
      case POST_SCHEDULE -> schedulePost.execute(new SchedulePostCommand(userId, target, later));
      case POST_REPUBLISH -> republishPost.execute(new RepublishPostCommand(userId, target));
      case NOTE -> composer.create(userId, NoteDrafts.draft("a note").build());
      case NOTE_THREAD ->
          composer.createThread(
              userId,
              List.of(NoteDrafts.draft("first").build(), NoteDrafts.draft("second").build()));
      case NOTE_REPLY ->
          composer.create(userId, NoteDrafts.draft("a reply").replyingTo(hostNoteId).build());
      case NOTE_SCHEDULE ->
          noteSchedules.schedule(userId, NoteDrafts.draft("for later").build(), later);
      case COMMENT ->
          createComment.execute(
              new CreateCommentCommand(userId, hostPostId, null, "a comment"), reader);
      case HIGHLIGHT -> highlight(userId);
      case HIGHLIGHT_REPLY ->
          createHighlightReply.execute(
              new CreateHighlightReplyCommand(userId, hostHighlightId, "a reply"), reader);
      case PUBLIC_COLLECTION ->
          collections.create(
              new CreateCollectionCommand(
                  userId, "모두가 보는 것", null, CollectionVisibility.PUBLIC, false));
      case COLLECTION_MADE_PUBLIC ->
          collections.edit(
              new EditCollectionCommand(
                  userId, target, "모두가 보는 것", null, CollectionVisibility.PUBLIC, null));
      case PUBLIC_COLLECTION_GROWN ->
          collections.connect(
              new ConnectBlockCommand(userId, target, ConnectionBlockType.POST, hostPostId, null));
    }
  }

  private Long highlight(Long userId) {
    return createHighlight
        .execute(
            new CreateHighlightCommand(userId, hostPostId, 0, null, 0, 5, "본문 문장", null),
            PostViewer.of(userId))
        .id();
  }

  private Long draft(Long authorId, String slug) {
    return transactions.execute(
        status -> {
          PostEntity post = new PostEntity(authorId, slug, "A titled post", "ko");
          post.updateTags(List.of(tag));
          return posts.save(post).getId();
        });
  }

  private Long collection(CollectionVisibility visibility) {
    return transactions.execute(
        status ->
            collectionRows
                .save(new CollectionEntity(writerId, "모아 둔 것", null, visibility, false))
                .getId());
  }

  private ReplacePostBlocksCommand body(Long authorId, Long postId) {
    return new ReplacePostBlocksCommand(
        authorId,
        postId,
        List.of(new ReplacePostBlocksCommand.BlockInput(PostBlockType.PARAGRAPH, LONG_BODY)),
        null,
        false);
  }

  private void claimUsername() {
    transactions.executeWithoutResult(
        status -> {
          UserEntity writer = users.findById(writerId).orElseThrow();
          writer.claimUsername("writer" + unique);
          users.save(writer);
        });
  }

  private List<PublicFeedItem> taggedFeed() {
    return feed.feed(null, PublicFeedQuery.from(null, tag, "recent", null, 0, 50)).items();
  }

  private Map<String, Object> rowsOf(Long userId) {
    Map<String, Object> rows = new LinkedHashMap<>();
    rows.put(
        "posts",
        jdbc.queryForList(
            "select id, status, scheduled_at, published_at from posts where user_id = ?"
                + " order by id",
            userId));
    rows.put(
        "collections",
        jdbc.queryForList(
            "select c.id, c.visibility, (select count(*) from collection_connection cc"
                + " where cc.collection_id = c.id) as connections from collection c"
                + " where c.owner_id = ? order by c.id",
            userId));
    rows.put("notes", count("note", "user_id", userId));
    rows.put("scheduledNotes", count("note_schedule", "user_id", userId));
    rows.put("comments", count("comment", "user_id", userId));
    rows.put("highlights", count("post_highlight", "user_id", userId));
    rows.put("highlightReplies", count("highlight_reply", "user_id", userId));
    return rows;
  }

  private long count(String table, String column, Long userId) {
    return jdbc.queryForObject(
        "select count(*) from " + table + " where " + column + " = ?", Long.class, userId);
  }
}
