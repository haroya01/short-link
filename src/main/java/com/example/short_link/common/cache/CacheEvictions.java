package com.example.short_link.common.cache;

import com.example.short_link.common.cleanup.PendingCleanups;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CacheEvictions {

  private final CacheManager cacheManager;
  private final PendingCleanups cleanups;

  // Returns once the entry is gone, or once the removal is left to be retried. It never throws: a
  // cache that cannot be reached must not turn a write that already committed into a failed one.
  public void evict(String cacheName, Object key) {
    cleanups.run("cache " + cacheName, String.valueOf(key), () -> evictNow(cacheName, key));
  }

  private void evictNow(String cacheName, Object key) {
    Cache cache = cacheManager.getCache(cacheName);
    if (cache != null) {
      cache.evictIfPresent(key);
    }
  }
}
