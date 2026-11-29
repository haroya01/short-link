package com.example.short_link.link.application;

import com.example.short_link.common.cache.CacheEvictions;
import com.example.short_link.common.cache.ProfileCacheInvalidator;
import com.example.short_link.common.transaction.AfterCommit;
import com.example.short_link.link.domain.LinkEntity;
import com.example.short_link.link.domain.ShortCode;
import java.util.Collection;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 리다이렉트가 읽는 link 캐시는 쓰기가 커밋된 뒤에 지우고, 삭제가 끝날 때까지 기다린다. 커밋 전에 지우면 그 사이 읽은 요청이 옛 행을 다시 캐시하고,
// Cache.evict는 삭제를 기다리지 않고 반환할 수 있다.
@Component
@RequiredArgsConstructor
public class LinkCacheEviction {

  static final String CACHE_NAME = "link";

  private final CacheEvictions evictions;
  private final ProfileCacheInvalidator profiles;

  public void evictAfterCommit(ShortCode shortCode) {
    if (shortCode == null) return;
    evictAllAfterCommit(List.of(shortCode));
  }

  public void evictAfterCommit(LinkEntity link) {
    evictLinksAfterCommit(List.of(link));
  }

  public void evictLinksAfterCommit(Collection<LinkEntity> links) {
    evictAllAfterCommit(links.stream().map(LinkEntity::getShortCode).toList());
    links.stream()
        .filter(LinkEntity::isOnProfile)
        .map(LinkEntity::getUserId)
        .distinct()
        .forEach(profiles::evictByUserId);
  }

  public void evictAllAfterCommit(Collection<ShortCode> shortCodes) {
    if (shortCodes.isEmpty()) return;
    List<ShortCode> keys = List.copyOf(shortCodes);
    AfterCommit.run(() -> keys.forEach(key -> evictions.evict(CACHE_NAME, key)));
  }
}
