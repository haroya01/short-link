package com.example.short_link.common.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.short_link.common.cleanup.PendingCleanups;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

class CacheEvictionsTest {

  private final CacheManager cacheManager = mock(CacheManager.class);
  private final Cache cache = mock(Cache.class);
  private final PendingCleanups cleanups = new PendingCleanups(10);
  private final CacheEvictions evictions = new CacheEvictions(cacheManager, cleanups);

  @Test
  void anEntryIsRemovedAndTheRemovalIsWaitedFor() {
    when(cacheManager.getCache("link")).thenReturn(cache);

    evictions.evict("link", "abc");

    verify(cache).evictIfPresent("abc");
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void aCacheThatIsNotConfiguredIsLeftAlone() {
    when(cacheManager.getCache("link")).thenReturn(null);

    assertThatNoException().isThrownBy(() -> evictions.evict("link", "abc"));
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void anEvictionTheCacheRefusesDoesNotThrowAndIsMadeAgainOnRetry() {
    when(cacheManager.getCache("link")).thenReturn(cache);
    doThrow(new IllegalStateException("redis is away"))
        .doReturn(true)
        .when(cache)
        .evictIfPresent("abc");

    assertThatNoException().isThrownBy(() -> evictions.evict("link", "abc"));
    assertThat(cleanups.size()).isEqualTo(1);

    cleanups.retry();

    verify(cache, times(2)).evictIfPresent("abc");
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void aCacheManagerThatCannotBeAskedDoesNotThrowAndIsAskedAgainOnRetry() {
    doThrow(new IllegalStateException("cache unavailable"))
        .doReturn(cache)
        .when(cacheManager)
        .getCache("link");

    assertThatNoException().isThrownBy(() -> evictions.evict("link", "abc"));
    cleanups.retry();

    verify(cache).evictIfPresent("abc");
    assertThat(cleanups.size()).isZero();
  }

  @Test
  void theSameKeyInTwoCachesWaitsSeparately() {
    when(cacheManager.getCache("link")).thenReturn(cache);
    Cache profiles = mock(Cache.class);
    when(cacheManager.getCache("public-profile-page")).thenReturn(profiles);
    doThrow(new IllegalStateException("redis is away")).when(cache).evictIfPresent("abc");
    doThrow(new IllegalStateException("redis is away")).when(profiles).evictIfPresent("abc");

    evictions.evict("link", "abc");
    evictions.evict("public-profile-page", "abc");

    assertThat(cleanups.size()).isEqualTo(2);
  }
}
