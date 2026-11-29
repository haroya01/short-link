package com.example.short_link.user.application.moderation;

import com.example.short_link.common.user.UserModerationGuard;
import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import com.example.short_link.user.exception.UserErrorCode;
import com.example.short_link.user.exception.UserException;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class UserModerationGuardAdapter implements UserModerationGuard {

  private final UserRepository userRepository;
  private final Clock clock;

  @Override
  @Transactional(readOnly = true)
  public void requireCanWrite(Long userId) {
    writer(userId);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean canWrite(Long userId) {
    return userRepository.findById(userId).map(u -> u.canWriteAt(clock.instant())).orElse(true);
  }

  @Override
  @Transactional(readOnly = true)
  public void requireCanPublish(Long userId) {
    UserEntity user = writer(userId);
    if (user != null && !user.hasUsername()) {
      throw new UserException(UserErrorCode.USERNAME_REQUIRED);
    }
  }

  @Override
  @Transactional(readOnly = true)
  public boolean canPublish(Long userId) {
    return userRepository.findById(userId).map(u -> u.canPublishAt(clock.instant())).orElse(true);
  }

  private UserEntity writer(Long userId) {
    if (userId == null) {
      return null;
    }
    UserEntity user = userRepository.findById(userId).orElse(null);
    if (user == null) {
      return null; // 인증 주체가 실제로 존재하지 않으면 이 게이트가 판단할 몫이 아니다(상위에서 처리).
    }
    if (user.isBanned()) {
      throw new UserException(UserErrorCode.ACCOUNT_BANNED);
    }
    if (user.isSuspendedAt(clock.instant())) {
      throw new UserException(UserErrorCode.ACCOUNT_SUSPENDED);
    }
    return user;
  }
}
