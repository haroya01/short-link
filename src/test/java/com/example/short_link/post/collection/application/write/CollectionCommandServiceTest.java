package com.example.short_link.post.collection.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.common.event.CollectionConnectedEvent;
import com.example.short_link.common.note.NoteBodyReader;
import com.example.short_link.common.user.UserModerationGuard;
import com.example.short_link.post.collection.application.CollectionUnlistedUrls;
import com.example.short_link.post.collection.domain.CollectionConnectionEntity;
import com.example.short_link.post.collection.domain.CollectionEntity;
import com.example.short_link.post.collection.domain.CollectionVisibility;
import com.example.short_link.post.collection.domain.ConnectionBlockType;
import com.example.short_link.post.collection.domain.repository.CollectionConnectionRepository;
import com.example.short_link.post.collection.domain.repository.CollectionRepository;
import com.example.short_link.post.domain.PostEntity;
import com.example.short_link.post.domain.PostHighlightEntity;
import com.example.short_link.post.domain.repository.PostHighlightRepository;
import com.example.short_link.post.domain.repository.PostRepository;
import com.example.short_link.post.exception.PostErrorCode;
import com.example.short_link.post.exception.PostException;
import com.example.short_link.user.exception.UserErrorCode;
import com.example.short_link.user.exception.UserException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class CollectionCommandServiceTest {

  @Mock private CollectionRepository collectionRepository;
  @Mock private CollectionConnectionRepository connectionRepository;
  @Mock private PostRepository postRepository;
  @Mock private PostHighlightRepository highlightRepository;
  @Mock private NoteBodyReader noteBodies;
  @Mock private ApplicationEventPublisher events;
  @Mock private UserModerationGuard moderation;

  private CollectionCommandService service;

  @BeforeEach
  void setUp() {
    service =
        new CollectionCommandService(
            collectionRepository,
            connectionRepository,
            postRepository,
            highlightRepository,
            noteBodies,
            events,
            new CollectionUnlistedUrls("https://blog.kurl.test"),
            moderation);
  }

  private CollectionEntity collection(long id, long ownerId, CollectionVisibility visibility) {
    CollectionEntity c = new CollectionEntity(ownerId, "느린 사고", null, visibility, false);
    ReflectionTestUtils.setField(c, "id", id);
    return c;
  }

  @Test
  void createsCollectionWithEchoedFields() {
    when(collectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    CollectionEntity saved =
        service.create(
            new CreateCollectionCommand(
                1L, "  느린 사고  ", "  오래 머문 글  ", CollectionVisibility.PUBLIC, false));

    assertThat(saved.getOwnerId()).isEqualTo(1L);
    assertThat(saved.getTitle()).isEqualTo("느린 사고");
    assertThat(saved.getDescription()).isEqualTo("오래 머문 글");
    assertThat(saved.getVisibility()).isEqualTo(CollectionVisibility.PUBLIC);
    assertThat(saved.isOrdered()).isFalse();
  }

  @Test
  void createKeepsTheOrderedFlag() {
    when(collectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    CollectionEntity saved =
        service.create(
            new CreateCollectionCommand(1L, "읽기 경로", null, CollectionVisibility.PUBLIC, true));

    assertThat(saved.isOrdered()).isTrue();
  }

  @Test
  void createDefaultsVisibilityToPrivateAndNullsBlankDescription() {
    when(collectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    CollectionEntity saved =
        service.create(new CreateCollectionCommand(1L, "제목", "   ", null, false));

    assertThat(saved.getVisibility()).isEqualTo(CollectionVisibility.PRIVATE);
    assertThat(saved.getDescription()).isNull();
  }

  @Test
  void createRejectsBlankTitle() {
    assertThatThrownBy(
            () ->
                service.create(
                    new CreateCollectionCommand(
                        1L, "   ", null, CollectionVisibility.PRIVATE, false)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_TITLE_REQUIRED);
    verify(collectionRepository, never()).save(any());
  }

  @Test
  void createClampsTitleToColumnCap() {
    when(collectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    String tooLong = "가".repeat(CollectionEntity.MAX_TITLE + 50);

    CollectionEntity saved =
        service.create(
            new CreateCollectionCommand(1L, tooLong, null, CollectionVisibility.PRIVATE, false));

    assertThat(saved.getTitle()).hasSize(CollectionEntity.MAX_TITLE);
  }

  @Test
  void editUpdatesFieldsWhenOwner() {
    CollectionEntity c = collection(10L, 1L, CollectionVisibility.PRIVATE);
    when(collectionRepository.findById(10L)).thenReturn(Optional.of(c));

    CollectionEntity result =
        service.edit(
            new EditCollectionCommand(
                1L, 10L, "  새 이름  ", "새 소개", CollectionVisibility.PUBLIC, null));

    assertThat(result.getTitle()).isEqualTo("새 이름");
    assertThat(result.getDescription()).isEqualTo("새 소개");
    assertThat(result.getVisibility()).isEqualTo(CollectionVisibility.PUBLIC);
  }

  @Test
  void editTurnsOrderOnAndOffAndKeepsItWhenNotSent() {
    CollectionEntity c = collection(10L, 1L, CollectionVisibility.PRIVATE);
    when(collectionRepository.findById(10L)).thenReturn(Optional.of(c));

    service.edit(new EditCollectionCommand(1L, 10L, "길", null, CollectionVisibility.PUBLIC, true));
    assertThat(c.isOrdered()).isTrue();

    service.edit(new EditCollectionCommand(1L, 10L, "길", null, CollectionVisibility.PUBLIC, null));
    assertThat(c.isOrdered()).isTrue();

    service.edit(new EditCollectionCommand(1L, 10L, "길", null, CollectionVisibility.PUBLIC, false));
    assertThat(c.isOrdered()).isFalse();
  }

  @Test
  void editRejectsBlankTitle() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));

    assertThatThrownBy(
            () ->
                service.edit(
                    new EditCollectionCommand(
                        1L, 10L, "  ", null, CollectionVisibility.PUBLIC, null)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_TITLE_REQUIRED);
  }

  @Test
  void editChecksOwnershipBeforeValidatingTitle() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 2L, CollectionVisibility.PRIVATE)));

    assertThatThrownBy(
            () ->
                service.edit(
                    new EditCollectionCommand(
                        1L, 10L, "  ", null, CollectionVisibility.PUBLIC, null)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_PERMISSION_DENIED);
  }

  private CollectionConnectionEntity connection(
      long refId, ConnectionBlockType type, int position) {
    return new CollectionConnectionEntity(10L, type, refId, null, position);
  }

  @Test
  void connectAppendsAtNextPositionAfterValidatingTarget() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    PostEntity post = new PostEntity(2L, "slug", "Title", "ko");
    ReflectionTestUtils.setField(post, "id", 5L);
    post.publish();
    when(postRepository.findById(5L)).thenReturn(Optional.of(post));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(
            List.of(
                connection(101L, ConnectionBlockType.POST, 1),
                connection(102L, ConnectionBlockType.POST, 3),
                connection(103L, ConnectionBlockType.NOTE, 2)));
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    CollectionConnectionEntity saved =
        service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, "  좋은 글  "));

    assertThat(saved.getPosition()).isEqualTo(4);
    assertThat(saved.getBlockType()).isEqualTo(ConnectionBlockType.POST);
    assertThat(saved.getWhy()).isEqualTo("좋은 글");
  }

  @Test
  void connectStartsAtPositionZeroWhenEmpty() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    when(noteBodies.exists(7L)).thenReturn(true);
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L)).thenReturn(List.of());
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    CollectionConnectionEntity saved =
        service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.NOTE, 7L, null));

    assertThat(saved.getPosition()).isZero();
    assertThat(saved.getWhy()).isNull();
  }

  @Test
  void connectIsIdempotentWhenAlreadyConnected() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    PostHighlightEntity hl = new PostHighlightEntity(6L, 1L, 0, 0, 0, 3, "q", null);
    ReflectionTestUtils.setField(hl, "id", 9L);
    when(highlightRepository.findById(9L)).thenReturn(Optional.of(hl));
    when(postRepository.findById(6L)).thenReturn(Optional.of(post(6L, 2L)));
    CollectionConnectionEntity existing =
        new CollectionConnectionEntity(10L, ConnectionBlockType.HIGHLIGHT, 9L, "old", 2);
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(List.of(existing));

    CollectionConnectionEntity result =
        service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.HIGHLIGHT, 9L, "new"));

    assertThat(result).isSameAs(existing);
    // 멱등이되 목소리는 갱신 — 새로 쓴 "왜"가 조용히 버려지지 않는다.
    assertThat(result.getWhy()).isEqualTo("new");
    verify(connectionRepository, never()).save(any());
    verify(events, never()).publishEvent(any(CollectionConnectedEvent.class));
  }

  @Test
  void reconnectWithoutWhyKeepsExistingWhy() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    PostHighlightEntity hl = new PostHighlightEntity(6L, 1L, 0, 0, 0, 3, "q", null);
    ReflectionTestUtils.setField(hl, "id", 9L);
    when(highlightRepository.findById(9L)).thenReturn(Optional.of(hl));
    when(postRepository.findById(6L)).thenReturn(Optional.of(post(6L, 2L)));
    CollectionConnectionEntity existing =
        new CollectionConnectionEntity(10L, ConnectionBlockType.HIGHLIGHT, 9L, "old", 2);
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(List.of(existing));

    CollectionConnectionEntity result =
        service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.HIGHLIGHT, 9L, "  "));

    // 빈/공백 "왜"는 갱신이 아니다 — 기존 목소리를 지우지 않는다.
    assertThat(result.getWhy()).isEqualTo("old");
    verify(connectionRepository, never()).save(any());
  }

  private PostEntity post(long id, long authorId) {
    PostEntity p = new PostEntity(authorId, "s" + id, "T" + id, "ko");
    ReflectionTestUtils.setField(p, "id", id);
    p.publish();
    return p;
  }

  private PostHighlightEntity highlight(long id, long authorId, long postId) {
    PostHighlightEntity h = new PostHighlightEntity(postId, authorId, 0, 0, 0, 3, "q", null);
    ReflectionTestUtils.setField(h, "id", id);
    return h;
  }

  private CollectionConnectedEvent capturePublishedEvent() {
    ArgumentCaptor<CollectionConnectedEvent> captor =
        ArgumentCaptor.forClass(CollectionConnectedEvent.class);
    verify(events).publishEvent(captor.capture());
    return captor.getValue();
  }

  @Test
  void connectingPostPublishesEventWithAuthorAndDedupedPriorContributors() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PUBLIC)));
    when(postRepository.findById(5L)).thenReturn(Optional.of(post(5L, 2L)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(
            List.of(
                connection(101L, ConnectionBlockType.POST, 0),
                connection(102L, ConnectionBlockType.POST, 1),
                connection(103L, ConnectionBlockType.POST, 2)));
    when(postRepository.findAllByIdIn(List.of(101L, 102L, 103L)))
        .thenReturn(List.of(post(101L, 3L), post(102L, 4L), post(103L, 3L)));
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null));

    CollectionConnectedEvent event = capturePublishedEvent();
    assertThat(event.actorUserId()).isEqualTo(1L);
    assertThat(event.collectionId()).isEqualTo(10L);
    assertThat(event.collectionName()).isEqualTo("느린 사고");
    assertThat(event.connectedPostId()).isEqualTo(5L);
    assertThat(event.connectedAuthorUserId()).isEqualTo(2L);
    assertThat(event.priorContributorUserIds()).containsExactly(3L, 4L);
  }

  @ParameterizedTest
  @EnumSource(
      value = CollectionVisibility.class,
      names = {"UNLISTED", "PRIVATE"})
  void connectingIntoACollectionThatIsNotPublicTellsNoOne(CollectionVisibility visibility) {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, visibility)));
    when(postRepository.findById(5L)).thenReturn(Optional.of(post(5L, 2L)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(List.of(connection(101L, ConnectionBlockType.POST, 0)));
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null));

    verify(events, never()).publishEvent(any(CollectionConnectedEvent.class));
  }

  @Test
  void aPublicCollectionIsMadeEditedAndGrownOnlyByAnAccountThatMayPublish() {
    UserException denied = new UserException(UserErrorCode.USERNAME_REQUIRED);
    doThrow(denied).when(moderation).requireCanPublish(1L);
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    when(collectionRepository.findById(11L))
        .thenReturn(Optional.of(collection(11L, 1L, CollectionVisibility.PUBLIC)));

    assertThatThrownBy(
            () ->
                service.create(
                    new CreateCollectionCommand(
                        1L, "느린 사고", null, CollectionVisibility.PUBLIC, false)))
        .isSameAs(denied);
    assertThatThrownBy(
            () ->
                service.edit(
                    new EditCollectionCommand(
                        1L, 10L, "느린 사고", null, CollectionVisibility.PUBLIC, null)))
        .isSameAs(denied);
    assertThatThrownBy(
            () ->
                service.connect(
                    new ConnectBlockCommand(1L, 11L, ConnectionBlockType.POST, 5L, null)))
        .isSameAs(denied);

    verify(collectionRepository, never()).save(any());
    verifyNoInteractions(connectionRepository, postRepository, events);
  }

  @ParameterizedTest
  @EnumSource(
      value = CollectionVisibility.class,
      names = {"UNLISTED", "PRIVATE"})
  void aCollectionThatIsNotPublicAsksNothingOfItsOwner(CollectionVisibility visibility) {
    when(collectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PUBLIC)));

    service.create(new CreateCollectionCommand(1L, "느린 사고", null, visibility, false));
    service.edit(new EditCollectionCommand(1L, 10L, "느린 사고", null, visibility, null));

    verifyNoInteractions(moderation);
  }

  @Test
  void rotatingTheKeyRetiresTheOldLinkAndReturnsTheNewOne() {
    CollectionEntity unlisted = collection(10L, 1L, CollectionVisibility.UNLISTED);
    String old = unlisted.getUnlistedKey();
    when(collectionRepository.findById(10L)).thenReturn(Optional.of(unlisted));

    String url = service.rotateUnlistedKey(1L, 10L);

    assertThat(unlisted.getUnlistedKey()).isNotEqualTo(old).hasSize(32);
    assertThat(url)
        .isEqualTo("https://blog.kurl.test/collections/10?k=" + unlisted.getUnlistedKey());
    assertThat(unlisted.isVisibleTo(2L, old)).isFalse();
  }

  @Test
  void onlyTheOwnerRotatesTheKey() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 2L, CollectionVisibility.UNLISTED)));

    assertThatThrownBy(() -> service.rotateUnlistedKey(1L, 10L))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_PERMISSION_DENIED);
  }

  @Test
  void priorContributorsExcludeTheWovenAuthorAndTheCurator() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PUBLIC)));
    when(postRepository.findById(5L)).thenReturn(Optional.of(post(5L, 2L)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(
            List.of(
                connection(101L, ConnectionBlockType.POST, 0),
                connection(102L, ConnectionBlockType.POST, 1),
                connection(103L, ConnectionBlockType.POST, 2)));
    when(postRepository.findAllByIdIn(List.of(101L, 102L, 103L)))
        .thenReturn(List.of(post(101L, 2L), post(102L, 1L), post(103L, 9L)));
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null));

    CollectionConnectedEvent event = capturePublishedEvent();
    assertThat(event.priorContributorUserIds()).containsExactly(9L);
  }

  @Test
  void connectingHighlightUsesHighlighterAsAuthorAndItsPostAsOccasion() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PUBLIC)));
    when(highlightRepository.findById(5L)).thenReturn(Optional.of(highlight(5L, 8L, 77L)));
    when(postRepository.findById(77L)).thenReturn(Optional.of(post(77L, 8L)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L)).thenReturn(List.of());
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.HIGHLIGHT, 5L, null));

    CollectionConnectedEvent event = capturePublishedEvent();
    assertThat(event.connectedAuthorUserId()).isEqualTo(8L);
    assertThat(event.connectedPostId()).isEqualTo(77L);
    assertThat(event.priorContributorUserIds()).isEmpty();
  }

  @Test
  void connectingHighlightResolvesPriorContributorsFromHighlightAuthorsInBulk() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PUBLIC)));
    when(postRepository.findById(5L)).thenReturn(Optional.of(post(5L, 2L)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(
            List.of(
                connection(201L, ConnectionBlockType.POST, 0),
                connection(202L, ConnectionBlockType.HIGHLIGHT, 1),
                connection(203L, ConnectionBlockType.HIGHLIGHT, 2)));
    when(postRepository.findAllByIdIn(List.of(201L))).thenReturn(List.of(post(201L, 3L)));
    when(highlightRepository.findAllByIdIn(List.of(202L, 203L)))
        .thenReturn(List.of(highlight(202L, 4L, 77L), highlight(203L, 4L, 78L)));
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null));

    CollectionConnectedEvent event = capturePublishedEvent();
    assertThat(event.priorContributorUserIds()).containsExactly(3L, 4L);
  }

  @Test
  void connectingNoteHasNoConnectedAuthorAndNotesDoNotContributeToPathGrew() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PUBLIC)));
    when(noteBodies.exists(5L)).thenReturn(true);
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(
            List.of(
                connection(301L, ConnectionBlockType.POST, 0),
                connection(302L, ConnectionBlockType.NOTE, 1)));
    when(postRepository.findAllByIdIn(List.of(301L))).thenReturn(List.of(post(301L, 3L)));
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.NOTE, 5L, null));

    CollectionConnectedEvent event = capturePublishedEvent();
    assertThat(event.connectedAuthorUserId()).isNull();
    assertThat(event.connectedPostId()).isNull();
    assertThat(event.priorContributorUserIds()).containsExactly(3L);
  }

  @Test
  void connectRejectsMissingTarget() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    when(postRepository.findById(5L)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.connect(
                    new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.CONNECTION_TARGET_NOT_FOUND);
    verify(connectionRepository, never()).save(any());
  }

  @Test
  void connectRejectsSomeoneElsesDraftAndAHighlightOnItAsIfMissing() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    PostEntity draft = new PostEntity(2L, "draft", "Draft", "ko");
    ReflectionTestUtils.setField(draft, "id", 5L);
    when(postRepository.findById(5L)).thenReturn(Optional.of(draft));
    when(highlightRepository.findById(9L)).thenReturn(Optional.of(highlight(9L, 2L, 5L)));

    for (ConnectBlockCommand cmd :
        List.of(
            new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null),
            new ConnectBlockCommand(1L, 10L, ConnectionBlockType.HIGHLIGHT, 9L, null))) {
      assertThatThrownBy(() -> service.connect(cmd))
          .isInstanceOf(PostException.class)
          .extracting(e -> ((PostException) e).errorCode())
          .isEqualTo(PostErrorCode.CONNECTION_TARGET_NOT_FOUND);
    }
    verify(connectionRepository, never()).save(any());
  }

  @Test
  void connectAcceptsTheCuratorsOwnDraftAndTheirHighlightOnIt() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    PostEntity draft = new PostEntity(1L, "draft", "Draft", "ko");
    ReflectionTestUtils.setField(draft, "id", 5L);
    when(postRepository.findById(5L)).thenReturn(Optional.of(draft));
    when(highlightRepository.findById(9L)).thenReturn(Optional.of(highlight(9L, 1L, 5L)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L)).thenReturn(List.of());
    when(connectionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

    assertThat(
            service.connect(new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null)))
        .isNotNull();
    assertThat(
            service.connect(
                new ConnectBlockCommand(1L, 10L, ConnectionBlockType.HIGHLIGHT, 9L, null)))
        .isNotNull();
  }

  @Test
  void connectRejectsForeignCollection() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 2L, CollectionVisibility.PRIVATE)));

    assertThatThrownBy(
            () ->
                service.connect(
                    new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_PERMISSION_DENIED);
  }

  @Test
  void connectThrowsWhenCollectionMissing() {
    when(collectionRepository.findById(10L)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.connect(
                    new ConnectBlockCommand(1L, 10L, ConnectionBlockType.POST, 5L, null)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_NOT_FOUND);
  }

  @Test
  void disconnectRemovesOwnConnection() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    CollectionConnectionEntity conn =
        new CollectionConnectionEntity(10L, ConnectionBlockType.POST, 5L, null, 0);
    ReflectionTestUtils.setField(conn, "id", 33L);
    when(connectionRepository.findById(33L)).thenReturn(Optional.of(conn));

    service.disconnect(1L, 10L, 33L);

    verify(connectionRepository).delete(conn);
  }

  @Test
  void disconnectRejectsConnectionOfAnotherCollection() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    CollectionConnectionEntity foreign =
        new CollectionConnectionEntity(99L, ConnectionBlockType.POST, 5L, null, 0);
    ReflectionTestUtils.setField(foreign, "id", 33L);
    when(connectionRepository.findById(33L)).thenReturn(Optional.of(foreign));

    assertThatThrownBy(() -> service.disconnect(1L, 10L, 33L))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.CONNECTION_NOT_FOUND);
    verify(connectionRepository, never()).delete(any());
  }

  @Test
  void deleteCollectionRemovesWhenOwner() {
    CollectionEntity c = collection(10L, 1L, CollectionVisibility.PRIVATE);
    when(collectionRepository.findById(10L)).thenReturn(Optional.of(c));

    service.deleteCollection(1L, 10L);

    verify(collectionRepository).delete(c);
  }

  @Test
  void deleteCollectionRejectsForeignOwner() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 2L, CollectionVisibility.PRIVATE)));

    assertThatThrownBy(() -> service.deleteCollection(1L, 10L))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_PERMISSION_DENIED);
    verify(collectionRepository, never()).delete(any());
  }

  private CollectionConnectionEntity conn(long id, int position) {
    CollectionConnectionEntity c =
        new CollectionConnectionEntity(10L, ConnectionBlockType.HIGHLIGHT, id, null, position);
    ReflectionTestUtils.setField(c, "id", id);
    return c;
  }

  @Test
  void reorderReassignsPositionsInGivenOrder() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    CollectionConnectionEntity a = conn(101L, 0);
    CollectionConnectionEntity b = conn(102L, 1);
    CollectionConnectionEntity c = conn(103L, 2);
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(List.of(a, b, c));

    service.reorder(1L, 10L, List.of(103L, 101L, 102L));

    assertThat(c.getPosition()).isZero();
    assertThat(a.getPosition()).isEqualTo(1);
    assertThat(b.getPosition()).isEqualTo(2);
  }

  @Test
  void reorderRejectsMismatchedIdSet() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 1L, CollectionVisibility.PRIVATE)));
    when(connectionRepository.findAllByCollectionIdOrderByPositionAsc(10L))
        .thenReturn(List.of(conn(101L, 0), conn(102L, 1)));

    assertThatThrownBy(() -> service.reorder(1L, 10L, List.of(101L, 999L)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_REORDER_MISMATCH);
  }

  @Test
  void reorderRejectsForeignCollection() {
    when(collectionRepository.findById(10L))
        .thenReturn(Optional.of(collection(10L, 2L, CollectionVisibility.PRIVATE)));

    assertThatThrownBy(() -> service.reorder(1L, 10L, List.of(1L)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.COLLECTION_PERMISSION_DENIED);
  }
}
