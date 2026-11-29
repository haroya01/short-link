package com.example.short_link.post.collection.application.write;

import com.example.short_link.common.event.CollectionConnectedEvent;
import com.example.short_link.common.note.NoteBodyReader;
import com.example.short_link.common.user.UserModerationGuard;
import com.example.short_link.post.application.access.PostAccessPolicy;
import com.example.short_link.post.collection.application.CollectionTargets;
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
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CollectionCommandService {

  private final CollectionRepository collectionRepository;
  private final CollectionConnectionRepository connectionRepository;
  private final PostRepository postRepository;
  private final PostHighlightRepository highlightRepository;
  private final NoteBodyReader noteBodies;
  private final ApplicationEventPublisher events;
  private final CollectionUnlistedUrls unlistedUrls;
  private final UserModerationGuard moderation;

  @Transactional
  public CollectionEntity create(CreateCollectionCommand cmd) {
    requireMayShow(cmd.userId(), cmd.visibility());
    return collectionRepository.save(
        new CollectionEntity(
            cmd.userId(), cmd.title(), cmd.description(), cmd.visibility(), cmd.ordered()));
  }

  @Transactional
  public void reorder(Long userId, Long collectionId, List<Long> orderedConnectionIds) {
    CollectionEntity collection = ownedCollection(userId, collectionId);
    List<CollectionConnectionEntity> connections =
        connectionRepository.findAllByCollectionIdOrderByPositionAsc(collection.getId());
    Map<Long, CollectionConnectionEntity> byId = new HashMap<>();
    for (CollectionConnectionEntity c : connections) byId.put(c.getId(), c);

    if (orderedConnectionIds.size() != connections.size()
        || !byId.keySet().equals(new HashSet<>(orderedConnectionIds))) {
      throw new PostException(PostErrorCode.COLLECTION_REORDER_MISMATCH, collectionId);
    }

    for (int i = 0; i < orderedConnectionIds.size(); i++) {
      byId.get(orderedConnectionIds.get(i)).reposition(i);
    }
  }

  @Transactional
  public CollectionEntity edit(EditCollectionCommand cmd) {
    CollectionEntity collection = ownedCollection(cmd.userId(), cmd.collectionId());
    requireMayShow(cmd.userId(), cmd.visibility());
    collection.edit(cmd.title(), cmd.description(), cmd.visibility());
    if (cmd.ordered() != null) collection.order(cmd.ordered());
    return collection;
  }

  @Transactional
  public CollectionConnectionEntity connect(ConnectBlockCommand cmd) {
    CollectionEntity collection = ownedCollection(cmd.userId(), cmd.collectionId());
    requireMayShow(cmd.userId(), collection.getVisibility());
    requireTargetExists(cmd.userId(), cmd.blockType(), cmd.refId());

    List<CollectionConnectionEntity> existing =
        connectionRepository.findAllByCollectionIdOrderByPositionAsc(collection.getId());

    CollectionConnectionEntity already =
        existing.stream()
            .filter(c -> c.getBlockType() == cmd.blockType() && c.getRefId().equals(cmd.refId()))
            .findFirst()
            .orElse(null);
    if (already != null) {
      String rewritten = normalizeWhy(cmd.why());
      if (rewritten != null && !rewritten.isBlank()) already.rewriteWhy(rewritten);
      return already;
    }

    int position =
        existing.stream().mapToInt(CollectionConnectionEntity::getPosition).max().orElse(-1) + 1;
    String why = normalizeWhy(cmd.why());

    CollectionConnectionEntity saved =
        connectionRepository.save(
            new CollectionConnectionEntity(
                collection.getId(), cmd.blockType(), cmd.refId(), why, position));

    if (collection.getVisibility() == CollectionVisibility.PUBLIC) {
      publishConnected(collection, cmd, existing);
    }
    return saved;
  }

  @Transactional
  public String rotateUnlistedKey(Long userId, Long collectionId) {
    CollectionEntity collection = ownedCollection(userId, collectionId);
    collection.rotateUnlistedKey();
    return unlistedUrls.of(collection);
  }

  // 리스너는 커밋 후 실행하므로 롤백 시 알림도 없다.
  private void publishConnected(
      CollectionEntity collection,
      ConnectBlockCommand cmd,
      List<CollectionConnectionEntity> priorConnections) {
    Long curatorId = cmd.userId();
    Long connectedAuthorId = authorOf(cmd.blockType(), cmd.refId());
    Long connectedPostId = occasioningPostId(cmd.blockType(), cmd.refId());

    List<Long> priorContributors =
        priorContributorAuthorIds(priorConnections, connectedAuthorId, curatorId);

    events.publishEvent(
        new CollectionConnectedEvent(
            curatorId,
            collection.getId(),
            collection.getTitle(),
            connectedPostId,
            connectedAuthorId,
            priorContributors,
            Instant.now()));
  }

  private Long authorOf(ConnectionBlockType blockType, Long refId) {
    return switch (blockType) {
      case POST -> postRepository.findById(refId).map(PostEntity::getUserId).orElse(null);
      case HIGHLIGHT ->
          highlightRepository.findById(refId).map(PostHighlightEntity::getUserId).orElse(null);
      case NOTE -> null;
    };
  }

  private Long occasioningPostId(ConnectionBlockType blockType, Long refId) {
    return switch (blockType) {
      case POST -> refId;
      case HIGHLIGHT ->
          highlightRepository.findById(refId).map(PostHighlightEntity::getPostId).orElse(null);
      case NOTE -> null;
    };
  }

  private List<Long> priorContributorAuthorIds(
      List<CollectionConnectionEntity> priorConnections, Long connectedAuthorId, Long curatorId) {
    List<Long> postIds = refIdsOf(priorConnections, ConnectionBlockType.POST);
    List<Long> highlightIds = refIdsOf(priorConnections, ConnectionBlockType.HIGHLIGHT);
    if (postIds.isEmpty() && highlightIds.isEmpty()) {
      return List.of();
    }

    Set<Long> authors = new LinkedHashSet<>();
    for (PostEntity post : postRepository.findAllByIdIn(postIds)) {
      authors.add(post.getUserId());
    }
    for (PostHighlightEntity highlight : highlightRepository.findAllByIdIn(highlightIds)) {
      authors.add(highlight.getUserId());
    }
    authors.remove(curatorId);
    if (connectedAuthorId != null) {
      authors.remove(connectedAuthorId);
    }
    return List.copyOf(authors);
  }

  private static List<Long> refIdsOf(
      List<CollectionConnectionEntity> connections, ConnectionBlockType blockType) {
    return connections.stream()
        .filter(c -> c.getBlockType() == blockType)
        .map(CollectionConnectionEntity::getRefId)
        .toList();
  }

  @Transactional
  public void disconnect(Long userId, Long collectionId, Long connectionId) {
    CollectionEntity collection = ownedCollection(userId, collectionId);
    CollectionConnectionEntity connection =
        connectionRepository
            .findById(connectionId)
            .filter(c -> c.getCollectionId().equals(collection.getId()))
            .orElseThrow(() -> new PostException(PostErrorCode.CONNECTION_NOT_FOUND, connectionId));
    connectionRepository.delete(connection);
  }

  @Transactional
  public void deleteCollection(Long userId, Long collectionId) {
    CollectionEntity collection = ownedCollection(userId, collectionId);
    // 연결 행은 FK ON DELETE CASCADE 로 함께 사라진다.
    collectionRepository.delete(collection);
  }

  private void requireMayShow(Long userId, CollectionVisibility visibility) {
    if (visibility == CollectionVisibility.PUBLIC) {
      moderation.requireCanPublish(userId);
    }
  }

  private CollectionEntity ownedCollection(Long userId, Long collectionId) {
    CollectionEntity collection =
        collectionRepository
            .findById(collectionId)
            .orElseThrow(() -> new PostException(PostErrorCode.COLLECTION_NOT_FOUND, collectionId));
    if (!collection.isOwnedBy(userId)) {
      throw new PostException(PostErrorCode.COLLECTION_PERMISSION_DENIED);
    }
    return collection;
  }

  private void requireTargetExists(Long userId, ConnectionBlockType blockType, Long refId) {
    boolean exists =
        switch (blockType) {
          case POST ->
              postRepository
                  .findById(refId)
                  .filter(post -> CollectionTargets.shows(post, userId))
                  .isPresent();
          case HIGHLIGHT ->
              highlightRepository
                  .findById(refId)
                  .filter(PostAccessPolicy::saidOpenly)
                  .flatMap(highlight -> postRepository.findById(highlight.getPostId()))
                  .filter(post -> CollectionTargets.shows(post, userId))
                  .isPresent();
          case NOTE -> noteBodies.exists(refId);
        };
    if (!exists) {
      throw new PostException(PostErrorCode.CONNECTION_TARGET_NOT_FOUND, refId);
    }
  }

  private static String normalizeWhy(String value) {
    if (value == null) return null;
    String stripped = value.strip();
    if (stripped.isEmpty()) return null;
    return stripped.length() > CollectionConnectionEntity.MAX_WHY
        ? stripped.substring(0, CollectionConnectionEntity.MAX_WHY)
        : stripped;
  }
}
