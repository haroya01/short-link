package com.example.short_link.post.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.common.collection.CollectionConnectionCleaner;
import com.example.short_link.common.event.PostHighlightedEvent;
import com.example.short_link.common.user.BlockEdge;
import com.example.short_link.common.user.UserBlockChecker;
import com.example.short_link.common.user.UserModerationGuard;
import com.example.short_link.post.application.access.PostAccessFixtures;
import com.example.short_link.post.application.access.PostViewer;
import com.example.short_link.post.application.read.HighlightRef;
import com.example.short_link.post.domain.PostEntity;
import com.example.short_link.post.domain.PostHighlightEntity;
import com.example.short_link.post.domain.repository.CommentRepository;
import com.example.short_link.post.domain.repository.PostHighlightReplyRepository;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class CreateHighlightUseCaseTest {

  @Mock private PostRepository postRepository;
  @Mock private PostHighlightRepository highlightRepository;
  @Mock private PostHighlightReplyRepository replyRepository;
  @Mock private CollectionConnectionCleaner connectionCleaner;
  @Mock private UserModerationGuard moderation;
  @Mock private UserBlockChecker blocks;
  @Mock private ApplicationEventPublisher events;

  private CreateHighlightUseCase useCase;

  @BeforeEach
  void setUp() {
    useCase =
        new CreateHighlightUseCase(
            new PostInteractionAccess(
                postRepository,
                mock(CommentRepository.class),
                highlightRepository,
                replyRepository,
                moderation,
                blocks,
                PostAccessFixtures.policy()),
            highlightRepository,
            replyRepository,
            connectionCleaner,
            events);
  }

  private PostEntity publishedPost(long id, long authorId) {
    PostEntity p = new PostEntity(authorId, "slug-" + id, "Title", "ko");
    p.publish();
    ReflectionTestUtils.setField(p, "id", id);
    return p;
  }

  private PostHighlightEntity highlight(long id, long postId, long userId) {
    PostHighlightEntity h = new PostHighlightEntity(postId, userId, 0, 0, 0, 3, "abc", null);
    ReflectionTestUtils.setField(h, "id", id);
    return h;
  }

  @Test
  void createsHighlightOnPublishedPost() {
    when(postRepository.findById(5L)).thenReturn(Optional.of(publishedPost(5L, 1L)));
    when(highlightRepository.save(any()))
        .thenAnswer(
            inv -> {
              PostHighlightEntity e = inv.getArgument(0);
              ReflectionTestUtils.setField(e, "id", 99L);
              return e;
            });

    HighlightRef ref =
        useCase.execute(
            new CreateHighlightCommand(1L, 5L, 2, null, 3, 10, "hello", "  메모  "),
            PostViewer.of(1L));

    assertThat(ref.id()).isEqualTo(99L);
    assertThat(ref.blockOrder()).isEqualTo(2);
    assertThat(ref.endBlockOrder()).isEqualTo(2);
    assertThat(ref.quote()).isEqualTo("hello");
    assertThat(ref.note()).isEqualTo("메모");
    verify(events, never()).publishEvent(any(Object.class));
  }

  @Test
  void highlightingSomeoneElsesPostTellsItsAuthor() {
    when(postRepository.findById(5L)).thenReturn(Optional.of(publishedPost(5L, 1L)));
    when(highlightRepository.save(any()))
        .thenAnswer(
            inv -> {
              PostHighlightEntity e = inv.getArgument(0);
              ReflectionTestUtils.setField(e, "id", 99L);
              return e;
            });

    useCase.execute(
        new CreateHighlightCommand(4L, 5L, 2, null, 3, 10, "hello", null), PostViewer.of(4L));

    verify(events).publishEvent(new PostHighlightedEvent(1L, 4L, 5L, "slug-5", "Title", 99L));
  }

  @Test
  void multiBlockHighlightRoundTripsEndBlockOrder() {
    when(postRepository.findById(5L)).thenReturn(Optional.of(publishedPost(5L, 1L)));
    when(highlightRepository.save(any()))
        .thenAnswer(
            inv -> {
              PostHighlightEntity e = inv.getArgument(0);
              ReflectionTestUtils.setField(e, "id", 99L);
              return e;
            });

    HighlightRef ref =
        useCase.execute(
            new CreateHighlightCommand(1L, 5L, 2, 5, 3, 1, "hello", null), PostViewer.of(1L));

    assertThat(ref.blockOrder()).isEqualTo(2);
    assertThat(ref.endBlockOrder()).isEqualTo(5);
  }

  @Test
  void rejectsEndBlockOrderBeforeBlockOrder() {
    assertThatThrownBy(
            () ->
                useCase.execute(
                    new CreateHighlightCommand(1L, 5L, 5, 2, 0, 3, "q", null), PostViewer.of(1L)))
        .isInstanceOf(IllegalArgumentException.class);
    verify(highlightRepository, never()).save(any());
  }

  @Test
  void blankNoteIsStoredAsNull() {
    when(postRepository.findById(5L)).thenReturn(Optional.of(publishedPost(5L, 1L)));
    when(highlightRepository.save(any()))
        .thenAnswer(
            inv -> {
              PostHighlightEntity e = inv.getArgument(0);
              ReflectionTestUtils.setField(e, "id", 99L);
              return e;
            });

    HighlightRef ref =
        useCase.execute(
            new CreateHighlightCommand(1L, 5L, 0, null, 0, 5, "q", "   "), PostViewer.of(1L));

    assertThat(ref.note()).isNull();
  }

  @Test
  void clampsQuoteToColumnCap() {
    when(postRepository.findById(5L)).thenReturn(Optional.of(publishedPost(5L, 1L)));
    when(highlightRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    String tooLong = "x".repeat(PostHighlightEntity.MAX_QUOTE + 500);

    HighlightRef ref =
        useCase.execute(
            new CreateHighlightCommand(1L, 5L, 0, null, 0, 5, tooLong, null), PostViewer.of(1L));

    assertThat(ref.quote()).hasSize(PostHighlightEntity.MAX_QUOTE);
  }

  @Test
  void rejectsMissingPost() {
    when(postRepository.findById(5L)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                useCase.execute(
                    new CreateHighlightCommand(1L, 5L, 0, null, 0, 5, "q", null),
                    PostViewer.of(1L)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.POST_NOT_FOUND);
  }

  @Test
  void rejectsUnpublishedPost() {
    PostEntity draft = new PostEntity(1L, "draft", "Draft", "ko");
    ReflectionTestUtils.setField(draft, "id", 5L);
    when(postRepository.findById(5L)).thenReturn(Optional.of(draft));

    assertThatThrownBy(
            () ->
                useCase.execute(
                    new CreateHighlightCommand(1L, 5L, 0, null, 0, 5, "q", null),
                    PostViewer.of(1L)))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.POST_NOT_FOUND);
  }

  @Test
  void blockedReaderCannotCreateAHighlightOrPublicNote() {
    when(postRepository.findById(5L)).thenReturn(Optional.of(publishedPost(5L, 7L)));
    when(blocks.isBlocked(BlockEdge.blocker(7L).blocked(1L))).thenReturn(true);

    assertThatThrownBy(
            () ->
                useCase.execute(
                    new CreateHighlightCommand(1L, 5L, 0, null, 0, 5, "quote", "public note"),
                    PostViewer.of(1L)))
        .isInstanceOf(PostException.class)
        .extracting(error -> ((PostException) error).errorCode())
        .isEqualTo(PostErrorCode.POST_INTERACTION_BLOCKED);
    verifyNoInteractions(highlightRepository, replyRepository, connectionCleaner);
  }

  @Test
  void moderatedReaderCannotCreateAHighlight() {
    UserException denied = new UserException(UserErrorCode.ACCOUNT_SUSPENDED);
    doThrow(denied).when(moderation).requireCanPublish(1L);

    assertThatThrownBy(
            () ->
                useCase.execute(
                    new CreateHighlightCommand(1L, 5L, 0, null, 0, 5, "quote", null),
                    PostViewer.of(1L)))
        .isSameAs(denied);
    verifyNoInteractions(postRepository, highlightRepository, replyRepository, connectionCleaner);
  }

  @Test
  void deleteRemovesOwnHighlightAndItsConnections() {
    PostHighlightEntity h = highlight(7L, 5L, 1L);
    when(highlightRepository.findById(7L)).thenReturn(Optional.of(h));

    useCase.delete(1L, 7L);

    verify(highlightRepository).delete(h);
    // Curator connections pointing at this highlight go with it — otherwise the count overstates.
    verify(connectionCleaner).purgeForHighlights(List.of(7L));
  }

  @Test
  void deleteRejectsForeignHighlight() {
    when(highlightRepository.findById(7L)).thenReturn(Optional.of(highlight(7L, 5L, 2L)));

    assertThatThrownBy(() -> useCase.delete(1L, 7L))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.HIGHLIGHT_PERMISSION_DENIED);
    verify(highlightRepository, never()).delete(any());
    verify(connectionCleaner, never()).purgeForHighlights(any());
  }

  @Test
  void deleteThrowsWhenMissing() {
    when(highlightRepository.findById(7L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> useCase.delete(1L, 7L))
        .isInstanceOf(PostException.class)
        .extracting(e -> ((PostException) e).errorCode())
        .isEqualTo(PostErrorCode.HIGHLIGHT_NOT_FOUND);
  }
}
