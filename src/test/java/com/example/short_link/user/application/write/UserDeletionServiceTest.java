package com.example.short_link.user.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.short_link.link.domain.LinkEntity;
import com.example.short_link.link.domain.ShortCode;
import com.example.short_link.link.domain.repository.LinkRepository;
import com.example.short_link.link.stats.domain.ClickEventEntity;
import com.example.short_link.link.stats.domain.repository.ClickEventRepository;
import com.example.short_link.link.stats.infrastructure.persistence.JpaClickEventRepository;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.DeviceTokenRepository;
import com.example.short_link.user.domain.repository.UserRepository;
import com.example.short_link.user.exception.UserException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Tag("integration")
class UserDeletionServiceTest {

  @Autowired private UserDeletionService deletionService;
  @Autowired private UserRepository userRepository;
  @Autowired private LinkRepository linkRepository;
  @Autowired private ClickEventRepository clickEventRepository;
  @Autowired private JpaClickEventRepository jpaClickEventRepository;
  @Autowired private RefreshTokenStore refreshTokenStore;
  @Autowired private DeviceTokenCommandService devices;
  @Autowired private DeviceTokenRepository deviceTokens;
  @Autowired private JdbcTemplate jdbc;
  @PersistenceContext private EntityManager em;

  @Test
  void cascadesAcrossUserLinksAndClicks() {
    UserEntity user = userRepository.save(new UserEntity("del@example.com", "google", "g-del"));
    LinkEntity link =
        linkRepository.save(new LinkEntity("https://example.com/x", "del0001", user.getId(), null));
    ClickEventEntity click =
        clickEventRepository.save(
            ClickEventEntity.builder().linkId(link.linkId()).bot(false).build());
    devices.register(user.getId(), "del-phone", "ios", null, "del-session");

    // deleteAccount is a soft delete — it just flags the row and revokes refresh tokens.
    // hardDelete is what the scheduled cleanup eventually runs to actually purge data.
    deletionService.deleteAccount(user.getId());
    assertThat(userRepository.findById(user.getId())).isPresent();
    assertThat(deviceTokens.findByToken("del-phone")).isEmpty();

    deletionService.hardDelete(user.getId());
    assertThat(userRepository.findById(user.getId())).isEmpty();
    assertThat(linkRepository.findByShortCode(new ShortCode("del0001"))).isEmpty();
    assertThat(jpaClickEventRepository.findById(click.getId())).isEmpty();
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void closingAnAccountRevokesItsSessionsOnceTheClosingCommits() {
    String tag = UUID.randomUUID().toString().substring(0, 8);
    UserEntity user =
        userRepository.save(new UserEntity("del-" + tag + "@example.com", "google", tag));
    refreshTokenStore.save(user.getId(), "jti-1", Duration.ofMinutes(5));
    try {
      deletionService.deleteAccount(user.getId());

      assertThat(refreshTokenStore.exists(user.getId(), "jti-1")).isFalse();
    } finally {
      jdbc.update("DELETE FROM audit_log WHERE actor_user_id = ?", user.getId());
      jdbc.update("DELETE FROM users WHERE id = ?", user.getId());
    }
  }

  @Test
  void leavesAnonymousLinksUntouched() {
    UserEntity user = userRepository.save(new UserEntity("del2@example.com", "google", "g-del2"));
    LinkEntity owned =
        linkRepository.save(new LinkEntity("https://example.com/y", "del0002", user.getId(), null));
    LinkEntity anonymous = linkRepository.save(new LinkEntity("https://example.com/z", "anon0001"));

    deletionService.hardDelete(user.getId());

    assertThat(linkRepository.findByShortCode(new ShortCode("del0002"))).isEmpty();
    assertThat(linkRepository.findByShortCode(new ShortCode("anon0001"))).isPresent();
  }

  @Test
  void throwsForUnknownUser() {
    assertThatThrownBy(() -> deletionService.deleteAccount(9_999_999L))
        .isInstanceOf(UserException.class);
  }

  // posts/comment/post_like/user_follow/notification 등 블로그 시대 FK 에는 ON DELETE CASCADE 가
  // 없다 — 슬라이스별 eraser 가 먼저 비워주지 않으면 users DELETE 가 FK 위반으로 영구 실패한다.
  @Test
  void hardDeleteClearsBlogAndSocialRowsBlockingTheUserDelete() {
    UserEntity author = userRepository.save(new UserEntity("blog@example.com", "google", "g-blog"));
    UserEntity other =
        userRepository.save(new UserEntity("other@example.com", "google", "g-other"));
    Long authorId = author.getId();
    Long otherId = other.getId();

    long authorPost = insertPost(authorId, "mine");
    long otherPost = insertPost(otherId, "theirs");
    jdbc.update("UPDATE posts SET like_count = 1 WHERE id = ?", otherPost);
    jdbc.update(
        "INSERT INTO post_block (post_id, block_type, content, block_order, created_at, updated_at)"
            + " VALUES (?, 'MARKDOWN', 'body', 0, NOW(6), NOW(6))",
        authorPost);
    jdbc.update(
        "INSERT INTO post_revision (post_id, version_number, title_snapshot, content_json,"
            + " created_at) VALUES (?, 1, 'title', '{}', NOW(6))",
        authorPost);
    jdbc.update(
        "INSERT INTO comment (post_id, user_id, body, created_at, updated_at)"
            + " VALUES (?, ?, 'mine on theirs', NOW(6), NOW(6))",
        otherPost,
        authorId);
    jdbc.update(
        "INSERT INTO comment (post_id, user_id, body, created_at, updated_at)"
            + " VALUES (?, ?, 'theirs on mine', NOW(6), NOW(6))",
        authorPost,
        otherId);
    jdbc.update(
        "INSERT INTO post_like (post_id, user_id, created_at) VALUES (?, ?, NOW(6))",
        otherPost,
        authorId);
    // comment_like / note_like / highlight_reply_like the author placed on *other*'s content —
    // these carry a user FK
    // without ON DELETE CASCADE (V88/V89) and otherwise trip the final users delete forever.
    jdbc.update(
        "INSERT INTO comment (post_id, user_id, body, created_at, updated_at)"
            + " VALUES (?, ?, 'theirs to like', NOW(6), NOW(6))",
        otherPost,
        otherId);
    Long likeableComment = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO comment_like (comment_id, user_id, created_at) VALUES (?, ?, NOW(6))",
        likeableComment,
        authorId);
    jdbc.update(
        "INSERT INTO post_highlight (post_id, user_id, block_order, start_offset, end_offset,"
            + " quote, created_at) VALUES (?, ?, 0, 0, 5, 'quote', NOW(6))",
        otherPost,
        otherId);
    Long otherHighlight = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO highlight_reply (highlight_id, user_id, body, created_at, updated_at)"
            + " VALUES (?, ?, 'theirs reply', NOW(6), NOW(6))",
        otherHighlight,
        otherId);
    Long otherReply = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO highlight_reply_like (highlight_reply_id, user_id, created_at)"
            + " VALUES (?, ?, NOW(6))",
        otherReply,
        authorId);
    jdbc.update(
        "INSERT INTO note (user_id, body, created_at) VALUES (?, 'theirs note', NOW(6))", otherId);
    Long otherNote = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO note_like (note_id, user_id, created_at) VALUES (?, ?, NOW(6))",
        otherNote,
        authorId);
    // web_push_subscription has no users FK at all — it silently orphaned before the eraser.
    jdbc.update(
        "INSERT INTO web_push_subscription (user_id, endpoint, p256dh, auth, created_at)"
            + " VALUES (?, 'https://push.example.com/a', 'p256', 'auth', NOW(6))",
        authorId);
    jdbc.update(
        "INSERT INTO user_follow (follower_id, following_id, created_at) VALUES (?, ?, NOW(6))",
        authorId,
        otherId);
    jdbc.update(
        "INSERT INTO user_follow (follower_id, following_id, created_at) VALUES (?, ?, NOW(6))",
        otherId,
        authorId);
    jdbc.update(
        "INSERT INTO notification (recipient_user_id, type, actor_user_id, created_at)"
            + " VALUES (?, 'LIKE', ?, NOW(6))",
        authorId,
        otherId);
    jdbc.update(
        "INSERT INTO notification (recipient_user_id, type, actor_user_id, created_at)"
            + " VALUES (?, 'LIKE', ?, NOW(6))",
        otherId,
        authorId);
    jdbc.update(
        "INSERT INTO series (user_id, slug, title, created_at, updated_at)"
            + " VALUES (?, 's1', 'series', NOW(6), NOW(6))",
        authorId);
    Long seriesId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    jdbc.update(
        "INSERT INTO series_subscription (user_id, series_id, created_at) VALUES (?, ?, NOW(6))",
        otherId,
        seriesId);
    jdbc.update(
        "INSERT INTO cta (user_id, label, url, created_at, updated_at)"
            + " VALUES (?, 'cta', 'https://example.com', NOW(6), NOW(6))",
        authorId);
    jdbc.update(
        "INSERT INTO blog_webhook (user_id, url, secret, events, created_at)"
            + " VALUES (?, 'https://example.com/hook', 'whsec-0123456789abcdef',"
            + " 'POST_PUBLISHED', NOW(6))",
        authorId);
    // link_notification / notification_preference — 링크 알림 피드와 그 타입별 옵트아웃. users FK 에
    // ON DELETE CASCADE 가 없어 eraser 가 비워주지 않으면 계정 영구삭제 후에도 남는다(방침 §8 삭제 약속).
    jdbc.update(
        "INSERT INTO link_notification (recipient_user_id, type, created_at)"
            + " VALUES (?, 'FIRST_CLICK', NOW(6))",
        authorId);
    jdbc.update(
        "INSERT INTO notification_preference (user_id, type, enabled, created_at)"
            + " VALUES (?, 'DIGEST', 0, NOW(6))",
        authorId);
    // blog_notification_preference — 블로그 벨 알림 옵트아웃(V108). users FK 가 아예 없어 eraser 가
    // 안 비우면 영구삭제 후 고아 행으로 남는다(link_notification 짝과 같은 클래스의 회귀 가드).
    jdbc.update(
        "INSERT INTO blog_notification_preference (user_id, type, enabled, created_at)"
            + " VALUES (?, 'MENTION', 0, NOW(6))",
        authorId);

    deletionService.hardDelete(authorId);
    // users DELETE 는 flush 시점에야 실행된다 — 강제로 내보내 FK 체크가 실제로 일어나게 한다
    // (테스트 롤백 속에서 증발하면 이 테스트는 아무것도 증명하지 못한다).
    em.flush();

    assertThat(userRepository.findById(authorId)).isEmpty();
    assertThat(userRepository.findById(otherId)).isPresent();
    assertThat(count("SELECT COUNT(*) FROM posts WHERE user_id = ?", authorId)).isZero();
    assertThat(count("SELECT COUNT(*) FROM posts WHERE user_id = ?", otherId)).isEqualTo(1);
    assertThat(
            count(
                "SELECT COUNT(*) FROM comment WHERE user_id = ? OR post_id = ?",
                authorId,
                authorPost))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM post_like WHERE user_id = ?", authorId)).isZero();
    assertThat(
            jdbc.queryForObject("SELECT like_count FROM posts WHERE id = ?", Long.class, otherPost))
        .isZero();
    assertThat(
            count(
                "SELECT COUNT(*) FROM user_follow WHERE follower_id = ? OR following_id = ?",
                authorId,
                authorId))
        .isZero();
    assertThat(
            count(
                "SELECT COUNT(*) FROM notification WHERE recipient_user_id = ? OR actor_user_id = ?",
                authorId,
                authorId))
        .isZero();
    assertThat(
            count("SELECT COUNT(*) FROM link_notification WHERE recipient_user_id = ?", authorId))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM notification_preference WHERE user_id = ?", authorId))
        .isZero();
    assertThat(
            count("SELECT COUNT(*) FROM blog_notification_preference WHERE user_id = ?", authorId))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM series WHERE user_id = ?", authorId)).isZero();
    assertThat(count("SELECT COUNT(*) FROM series_subscription WHERE series_id = ?", seriesId))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM cta WHERE user_id = ?", authorId)).isZero();
    assertThat(count("SELECT COUNT(*) FROM blog_webhook WHERE user_id = ?", authorId)).isZero();
    assertThat(count("SELECT COUNT(*) FROM comment_like WHERE user_id = ?", authorId)).isZero();
    assertThat(count("SELECT COUNT(*) FROM highlight_reply_like WHERE user_id = ?", authorId))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM highlight_reply WHERE id = ?", otherReply)).isEqualTo(1);
    assertThat(count("SELECT COUNT(*) FROM note_like WHERE user_id = ?", authorId)).isZero();
    assertThat(count("SELECT COUNT(*) FROM note WHERE id = ?", otherNote)).isEqualTo(1);
    assertThat(count("SELECT COUNT(*) FROM web_push_subscription WHERE user_id = ?", authorId))
        .isZero();
  }

  private long insertPost(Long userId, String slug) {
    jdbc.update(
        "INSERT INTO posts (user_id, slug, title, status, created_at, updated_at)"
            + " VALUES (?, ?, 'title', 'PUBLISHED', NOW(6), NOW(6))",
        userId,
        slug);
    Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    return id == null ? -1 : id;
  }

  private long count(String sql, Object... args) {
    Long n = jdbc.queryForObject(sql, Long.class, args);
    return n == null ? -1 : n;
  }
}
