package com.example.short_link.profile.application;

import com.example.short_link.common.cache.CacheEvictions;
import com.example.short_link.common.cache.ProfileCacheInvalidator;
import com.example.short_link.common.transaction.AfterCommit;
import com.example.short_link.common.user.Usernames;
import com.example.short_link.user.application.read.UserSummary;
import com.example.short_link.user.application.read.UserSummaryReader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ProfileCacheEviction implements ProfileCacheInvalidator {

  public static final String CACHE_NAME = "public-profile-page";

  private final CacheEvictions evictions;
  private final UserSummaryReader users;

  @Override
  public void evictByUsername(String username) {
    if (username == null || username.isBlank()) return;
    String key = Usernames.canonical(username);
    AfterCommit.run(() -> evictions.evict(CACHE_NAME, key));
  }

  @Override
  public void evictByUserId(Long userId) {
    if (userId == null) return;
    users.find(userId).map(UserSummary::username).ifPresent(this::evictByUsername);
  }
}
