package com.example.short_link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.example.short_link.admin.application.read.BlockedDomainCache;
import com.example.short_link.admin.application.write.BlockDomainUseCase;
import com.example.short_link.common.cleanup.PendingCleanups;
import com.example.short_link.common.counter.RedisWindowCounter;
import com.example.short_link.common.lock.RedisDistributedLock;
import com.example.short_link.common.user.UserModerationPort;
import com.example.short_link.link.application.dto.CachedLink;
import com.example.short_link.link.application.read.CachedLinkLoader;
import com.example.short_link.link.domain.LinkEntity;
import com.example.short_link.link.domain.ShortCode;
import com.example.short_link.link.domain.repository.LinkRepository;
import com.example.short_link.link.moderation.application.LinkModerationService;
import com.example.short_link.link.moderation.domain.LinkDisableReason;
import com.example.short_link.support.FaultyRedis;
import com.example.short_link.user.application.JwtTokenService;
import com.example.short_link.user.application.SessionChannel;
import com.example.short_link.user.application.write.AuthService;
import com.example.short_link.user.application.write.RefreshTokenStore;
import com.example.short_link.user.application.write.UserDeletionService;
import com.example.short_link.user.domain.RefreshToken;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import com.example.short_link.user.exception.UserErrorCode;
import com.example.short_link.user.exception.UserException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class RedisOutageIntegrationTest {

  private static final FaultyRedis REDIS = FaultyRedis.inFrontOfTheTestRedis();
  private static final Duration ONE_COMMAND = Duration.ofSeconds(3);

  @DynamicPropertySource
  static void throughTheFaultyLine(DynamicPropertyRegistry registry) {
    REDIS.route(registry);
  }

  @Autowired private RedisWindowCounter counter;
  @Autowired private RedisDistributedLock lock;
  @Autowired private CachedLinkLoader links;
  @Autowired private LinkRepository linkRepository;
  @Autowired private StringRedisTemplate redis;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private LinkModerationService moderation;
  @Autowired private CacheManager cacheManager;
  @Autowired private PendingCleanups cleanups;
  @Autowired private BlockDomainUseCase blockDomain;
  @Autowired private BlockedDomainCache blockedDomains;
  @Autowired private UserModerationPort userModeration;
  @Autowired private UserDeletionService deletion;
  @Autowired private AuthService auth;
  @Autowired private JwtTokenService jwt;
  @Autowired private RefreshTokenStore refreshTokens;
  @Autowired private UserRepository users;

  private String code;
  private String domain;
  private Long userId;

  @AfterEach
  void healAndForget() {
    REDIS.heal();
    assertTimeoutPreemptively(Duration.ofSeconds(40), this::waitUntilRedisAnswers);
    cleanups.retry();
    assertThat(cleanups.size()).isZero();
    if (domain != null) {
      jdbc.update("DELETE FROM blocked_domain WHERE domain = ?", domain);
      blockedDomains.evictNow();
    }
    if (userId != null) {
      refreshTokens.deleteAllForUser(userId);
      jdbc.update("DELETE FROM audit_log WHERE actor_user_id = ?", userId);
      jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }
    if (code != null) {
      jdbc.update(
          "DELETE m FROM link_moderation m JOIN link l ON l.id = m.link_id WHERE l.short_code = ?",
          code);
      jdbc.update("DELETE FROM link WHERE short_code = ?", code);
    }
  }

  @Test
  void aRedisThatStopsAnsweringFailsACommandWithinTheTimeout() {
    REDIS.hang();

    assertTimeoutPreemptively(
        ONE_COMMAND,
        () ->
            assertThatThrownBy(() -> counter.increment(key(), Duration.ofMinutes(1)))
                .isInstanceOf(DataAccessException.class));
  }

  @Test
  void aRedisThatWentAwayFailsACommandWithinTheTimeoutInsteadOfQueueingIt() {
    counter.increment(key(), Duration.ofMinutes(1));
    REDIS.drop();

    assertTimeoutPreemptively(
        ONE_COMMAND,
        () ->
            assertThatThrownBy(() -> lock.tryAcquire(key(), Duration.ofMinutes(1)))
                .isInstanceOf(DataAccessException.class));
  }

  @Test
  void aRedirectLookupFallsBackToTheDatabaseWithinTheTimeoutWhileRedisHangs() {
    code = "ro" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    linkRepository.save(
        new LinkEntity("https://example.com/landing", code, null, Instant.now().plusSeconds(3600)));
    REDIS.hang();

    CachedLink link =
        assertTimeoutPreemptively(
            ONE_COMMAND.multipliedBy(2), () -> links.loadByShortCode(new ShortCode(code)));

    assertThat(link.originalUrl()).isEqualTo("https://example.com/landing");
  }

  @Test
  void aLinkTakenDownWhileRedisIsAwayStaysTakenDownWithoutFailingTheCall() {
    code = "ro" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    linkRepository.save(
        new LinkEntity("https://example.com/landing", code, null, Instant.now().plusSeconds(3600)));
    REDIS.drop();

    boolean disabled =
        assertTimeoutPreemptively(
            ONE_COMMAND.multipliedBy(2),
            () -> moderation.disable(null, new ShortCode(code), LinkDisableReason.ADMIN));

    assertThat(disabled).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM link_moderation m JOIN link l ON l.id = m.link_id"
                    + " WHERE l.short_code = ?",
                Long.class,
                code))
        .isEqualTo(1L);
  }

  @Test
  void aCachedLinkTakenDownWhileRedisIsAwayLeavesTheCacheOnceRedisIsBack() {
    code = "ro" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    ShortCode shortCode = new ShortCode(code);
    linkRepository.save(
        new LinkEntity("https://example.com/landing", code, null, Instant.now().plusSeconds(3600)));
    Cache cache = cacheManager.getCache("link");
    links.loadByShortCode(shortCode);
    awaitCached(cache, shortCode);
    REDIS.drop();

    moderation.disable(null, shortCode, LinkDisableReason.ADMIN);
    backOnline();

    assertThat(cache.get(shortCode)).as("the copy from before the outage").isNotNull();
    cleanups.retry();
    assertThat(cache.get(shortCode)).isNull();
  }

  @Test
  void blockingADomainWhileRedisIsAwaySucceedsAndTheCachedListIsDroppedOnceRedisIsBack() {
    domain = "outage-" + UUID.randomUUID().toString().substring(0, 8) + ".test";
    Cache cache = cacheManager.getCache(BlockedDomainCache.CACHE_NAME);
    blockedDomains.currentBlockedSet();
    awaitCached(cache, BlockedDomainCache.CACHE_KEY);
    REDIS.drop();

    assertThatNoException().isThrownBy(() -> blockDomain.execute(domain, "outage", null));
    backOnline();

    assertThat(blockedDomains.currentBlockedSet().contains(domain))
        .as("the list cached before the outage")
        .isFalse();
    cleanups.retry();
    assertThat(blockedDomains.currentBlockedSet().contains(domain)).isTrue();
  }

  @Test
  void banningAnAccountWhileRedisIsAwayCommitsAndItsSessionsGoOnceRedisIsBack() {
    UserEntity user = newUser();
    refreshTokens.save(userId, "before-ban", Duration.ofMinutes(5));
    REDIS.drop();

    assertThatNoException().isThrownBy(() -> userModeration.ban(null, userId));
    backOnline();

    assertThat(users.findById(user.getId()).orElseThrow().isBanned()).isTrue();
    assertThat(refreshTokens.exists(userId, "before-ban")).isTrue();
    cleanups.retry();
    assertThat(refreshTokens.exists(userId, "before-ban")).isFalse();
  }

  @Test
  void anAccountClosedWhileRedisIsAwayKeepsTheSessionItSignsInWithAfterwards() {
    UserEntity user = newUser();
    refreshTokens.save(userId, "before-closing", Duration.ofMinutes(5));
    REDIS.drop();

    assertThatNoException().isThrownBy(() -> deletion.deleteAccount(userId));
    backOnline();

    assertThat(users.findById(userId).orElseThrow().isDeleted()).isTrue();
    AuthService.TokenLoginResult.Tokens signedIn =
        (AuthService.TokenLoginResult.Tokens)
            auth.loginWithOAuth(user.getEmail(), "google", user.getOauthId());
    String newSession = jwt.parseRefreshToken(signedIn.issued().refreshToken()).jti();
    cleanups.retry();

    assertThat(refreshTokens.exists(userId, "before-closing")).isFalse();
    assertThat(refreshTokens.exists(userId, newSession)).isTrue();
  }

  @Test
  void aSessionLoggedOutWhileRedisIsAwayCannotBeRefreshedOnceRedisIsBack() {
    newUser();
    RefreshToken refresh =
        jwt.createRefreshToken(userId, UUID.randomUUID().toString(), SessionChannel.WEB);
    refreshTokens.save(userId, refresh.jti(), Duration.ofMinutes(5));
    REDIS.drop();

    auth.logout(refresh.token());
    backOnline();

    assertThatThrownBy(() -> auth.refresh(refresh.token(), SessionChannel.WEB))
        .isInstanceOfSatisfying(
            UserException.class,
            e -> assertThat(e.errorCode()).isEqualTo(UserErrorCode.INVALID_REFRESH_TOKEN));
    assertThat(refreshTokens.exists(userId, refresh.jti())).isFalse();
  }

  private UserEntity newUser() {
    String tag = UUID.randomUUID().toString().substring(0, 8);
    UserEntity user = users.save(new UserEntity("outage-" + tag + "@example.com", "google", tag));
    userId = user.getId();
    return user;
  }

  private void backOnline() {
    REDIS.heal();
    assertTimeoutPreemptively(Duration.ofSeconds(40), this::waitUntilRedisAnswers);
  }

  private static void awaitCached(Cache cache, Object key) {
    for (int i = 0; i < 500 && cache.get(key) == null; i++) {
      Thread.onSpinWait();
    }
    assertThat(cache.get(key)).isNotNull();
  }

  private void waitUntilRedisAnswers() throws InterruptedException {
    while (true) {
      try {
        redis.opsForValue().get(key());
        return;
      } catch (DataAccessException stillDown) {
        Thread.sleep(200);
      }
    }
  }

  private static String key() {
    return "redis-outage-test:" + UUID.randomUUID();
  }
}
