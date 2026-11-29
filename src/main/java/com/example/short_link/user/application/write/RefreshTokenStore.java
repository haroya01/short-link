package com.example.short_link.user.application.write;

import java.time.Duration;

public interface RefreshTokenStore {
  void save(Long userId, String jti, Duration ttl);

  boolean exists(Long userId, String jti);

  // Removes the live token and leaves its rotation-grace marker as one atomic step. Only the caller
  // that removed the token gets true, and by then every other caller can already see the marker.
  boolean consume(Long userId, String jti, Duration graceTtl);

  // delete, deleteAllForUser and endSession never fail the caller: a revocation the store could not
  // take is retried until it does, and deleteAllForUser waits for the transaction around it to
  // commit. save and consume apply the user's waiting revocations first, so none lands on a newer
  // token.
  void delete(Long userId, String jti);

  void deleteAllForUser(Long userId);

  boolean wasRecentlyRotated(Long userId, String jti);

  void endSession(Long userId, String sessionId, Duration ttl);

  boolean sessionEnded(Long userId, String sessionId);
}
