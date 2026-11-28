package com.example.short_link.profile.application;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.short_link.common.cache.CacheEvictions;
import com.example.short_link.common.cleanup.PendingCleanups;
import com.example.short_link.user.application.read.UserSummaryReader;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

class ProfileCacheEvictionTest {

  private final CacheManager cacheManager = mock(CacheManager.class);
  private final UserRepository userRepository = mock(UserRepository.class);
  private final ProfileCacheEviction eviction =
      new ProfileCacheEviction(
          new CacheEvictions(cacheManager, new PendingCleanups(10)),
          new UserSummaryReader(userRepository));

  @Test
  void evictByUsernameNormalizesToLowerCase() {
    Cache cache = mock(Cache.class);
    when(cacheManager.getCache(ProfileCacheEviction.CACHE_NAME)).thenReturn(cache);

    eviction.evictByUsername("  Alice  ");

    verify(cache).evictIfPresent("alice");
  }

  @Test
  void evictByUsernameNoOpsOnBlank() {
    eviction.evictByUsername(null);
    eviction.evictByUsername("   ");
    verify(cacheManager, never()).getCache(any());
  }

  @Test
  void evictByUsernameNoOpsWhenCacheMissing() {
    when(cacheManager.getCache(ProfileCacheEviction.CACHE_NAME)).thenReturn(null);
    eviction.evictByUsername("alice");
  }

  @Test
  void cacheLookupFailureDoesNotFailTheProfileWrite() {
    when(cacheManager.getCache(ProfileCacheEviction.CACHE_NAME))
        .thenThrow(new IllegalStateException("cache unavailable"));

    assertThatNoException().isThrownBy(() -> eviction.evictByUsername("alice"));
  }

  @Test
  void cacheEvictionFailureDoesNotFailTheProfileWrite() {
    Cache cache = mock(Cache.class);
    when(cacheManager.getCache(ProfileCacheEviction.CACHE_NAME)).thenReturn(cache);
    doThrow(new IllegalStateException("cache unavailable")).when(cache).evictIfPresent("alice");

    assertThatNoException().isThrownBy(() -> eviction.evictByUsername("alice"));

    verify(cache).evictIfPresent("alice");
  }

  @Test
  void evictByUserIdLooksUpAndDelegates() {
    Cache cache = mock(Cache.class);
    when(cacheManager.getCache(ProfileCacheEviction.CACHE_NAME)).thenReturn(cache);
    UserEntity user = mock(UserEntity.class);
    when(user.getUsername()).thenReturn("bob");
    when(userRepository.findById(42L)).thenReturn(Optional.of(user));

    eviction.evictByUserId(42L);

    verify(cache).evictIfPresent("bob");
  }

  @Test
  void evictByUserIdNoOpsForNullId() {
    eviction.evictByUserId(null);
    verify(userRepository, never()).findById(any());
  }

  @Test
  void evictByUserIdNoOpsWhenUserMissing() {
    when(userRepository.findById(99L)).thenReturn(Optional.empty());
    eviction.evictByUserId(99L);
    verify(cacheManager, never()).getCache(any());
  }

  @Test
  void evictByUserIdNoOpsWhenUserHasNoUsername() {
    UserEntity user = mock(UserEntity.class);
    when(user.getUsername()).thenReturn(null);
    when(userRepository.findById(99L)).thenReturn(Optional.of(user));
    eviction.evictByUserId(99L);
    verify(cacheManager, never()).getCache(any());
  }
}
