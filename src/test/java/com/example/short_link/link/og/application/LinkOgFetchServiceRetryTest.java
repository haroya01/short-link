package com.example.short_link.link.og.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.short_link.common.cache.CacheEvictions;
import com.example.short_link.common.cache.ProfileCacheInvalidator;
import com.example.short_link.common.cleanup.PendingCleanups;
import com.example.short_link.link.application.LinkCacheEviction;
import com.example.short_link.link.application.dto.OgMetadata;
import com.example.short_link.link.application.properties.OgFetchProperties;
import com.example.short_link.link.domain.LinkEntity;
import com.example.short_link.link.domain.ShortCode;
import com.example.short_link.link.domain.repository.LinkRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NoOpCacheManager;

class LinkOgFetchServiceRetryTest {

  @Test
  void anEarlierAttemptIsRecordedForRetry() {
    OgScraper scraper = mock(OgScraper.class);
    when(scraper.fetch(any())).thenReturn(OgMetadata.empty());

    LinkRepository repo = mock(LinkRepository.class);
    LinkEntity entity = link("retry001", "https://example.com/x");
    when(repo.findByShortCode(new ShortCode("retry001"))).thenReturn(Optional.of(entity));

    LinkOgFetchService listener =
        new LinkOgFetchService(
            scraper,
            repo,
            new SimpleMeterRegistry(),
            new LinkCacheEviction(
                evictionsOn(new NoOpCacheManager()), mock(ProfileCacheInvalidator.class)),
            new OgFetchProperties(3, 30, true));

    listener.refresh(new ShortCode("retry001"), "https://example.com/x");

    verify(repo).recordOgFetchFailed(eq(1L), any(Instant.class), eq(true));
  }

  @Test
  void theLastAttemptIsRecordedWithoutRetry() {
    OgScraper scraper = mock(OgScraper.class);
    when(scraper.fetch(any())).thenReturn(OgMetadata.empty());

    LinkRepository repo = mock(LinkRepository.class);
    LinkEntity entity = link("retry002", "https://example.com/x");
    setField(entity, "ogFetchAttempts", 2);
    when(repo.findByShortCode(new ShortCode("retry002"))).thenReturn(Optional.of(entity));

    LinkOgFetchService listener =
        new LinkOgFetchService(
            scraper,
            repo,
            new SimpleMeterRegistry(),
            new LinkCacheEviction(
                evictionsOn(new NoOpCacheManager()), mock(ProfileCacheInvalidator.class)),
            new OgFetchProperties(3, 30, true));

    listener.refresh(new ShortCode("retry002"), "https://example.com/x");

    verify(repo).recordOgFetchFailed(eq(1L), any(Instant.class), eq(false));
  }

  private static LinkEntity link(String shortCode, String url) {
    LinkEntity e = new LinkEntity(url, shortCode);
    setField(e, "id", 1L);
    setField(e, "createdAt", Instant.now());
    return e;
  }

  private static void setField(Object target, String name, Object value) {
    try {
      Class<?> c = target.getClass();
      while (c != null) {
        try {
          Field f = c.getDeclaredField(name);
          f.setAccessible(true);
          f.set(target, value);
          return;
        } catch (NoSuchFieldException ignored) {
          c = c.getSuperclass();
        }
      }
      throw new NoSuchFieldException(name);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private static CacheEvictions evictionsOn(CacheManager cacheManager) {
    return new CacheEvictions(cacheManager, new PendingCleanups(10));
  }
}
