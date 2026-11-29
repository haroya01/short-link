package com.example.short_link.user.application.moderation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import com.example.short_link.user.exception.UserErrorCode;
import com.example.short_link.user.exception.UserException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UserModerationGuardAdapterTest {

  private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

  @Mock private UserRepository users;

  private UserModerationGuardAdapter guard() {
    return new UserModerationGuardAdapter(users, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private UserEntity stored(String username) {
    UserEntity user = new UserEntity("writer@x.com", "google", "g-writer");
    if (username != null) {
      user.claimUsername(username);
    }
    when(users.findById(7L)).thenReturn(Optional.of(user));
    return user;
  }

  private static void assertRefused(ThrowingCallable write, UserErrorCode code) {
    assertThatThrownBy(write)
        .isInstanceOfSatisfying(
            UserException.class, e -> assertThat(e.errorCode()).isEqualTo(code));
  }

  @Test
  void anAccountWithoutAUsernameWritesButDoesNotPublish() {
    stored(null);

    assertThatCode(() -> guard().requireCanWrite(7L)).doesNotThrowAnyException();
    assertThat(guard().canWrite(7L)).isTrue();
    assertRefused(() -> guard().requireCanPublish(7L), UserErrorCode.USERNAME_REQUIRED);
    assertThat(guard().canPublish(7L)).isFalse();
  }

  @Test
  void aBlankUsernameCountsAsNone() {
    stored(" ");

    assertRefused(() -> guard().requireCanPublish(7L), UserErrorCode.USERNAME_REQUIRED);
    assertThat(guard().canPublish(7L)).isFalse();
  }

  @Test
  void anAccountWithAUsernameWritesAndPublishes() {
    stored("writer");

    assertThatCode(() -> guard().requireCanWrite(7L)).doesNotThrowAnyException();
    assertThatCode(() -> guard().requireCanPublish(7L)).doesNotThrowAnyException();
    assertThat(guard().canWrite(7L)).isTrue();
    assertThat(guard().canPublish(7L)).isTrue();
  }

  @Test
  void aSuspensionIsToldBeforeTheMissingUsernameAndEndsWhenItsTimeIsUp() {
    UserEntity user = stored(null);
    user.suspend(NOW.plusSeconds(60));

    assertRefused(() -> guard().requireCanWrite(7L), UserErrorCode.ACCOUNT_SUSPENDED);
    assertRefused(() -> guard().requireCanPublish(7L), UserErrorCode.ACCOUNT_SUSPENDED);
    assertThat(guard().canWrite(7L)).isFalse();
    assertThat(guard().canPublish(7L)).isFalse();

    user.suspend(NOW.minusSeconds(60));

    assertThatCode(() -> guard().requireCanWrite(7L)).doesNotThrowAnyException();
    assertRefused(() -> guard().requireCanPublish(7L), UserErrorCode.USERNAME_REQUIRED);
  }

  @Test
  void aBannedAccountNeitherWritesNorPublishesWhateverItsUsername() {
    UserEntity user = stored("writer");
    user.ban();

    assertRefused(() -> guard().requireCanWrite(7L), UserErrorCode.ACCOUNT_BANNED);
    assertRefused(() -> guard().requireCanPublish(7L), UserErrorCode.ACCOUNT_BANNED);
    assertThat(guard().canWrite(7L)).isFalse();
    assertThat(guard().canPublish(7L)).isFalse();
  }

  @Test
  void anAccountThatIsNotThereIsLeftToTheCaller() {
    when(users.findById(8L)).thenReturn(Optional.empty());

    assertThatCode(() -> guard().requireCanWrite(8L)).doesNotThrowAnyException();
    assertThatCode(() -> guard().requireCanPublish(8L)).doesNotThrowAnyException();
    assertThat(guard().canWrite(8L)).isTrue();
    assertThat(guard().canPublish(8L)).isTrue();
  }

  @Test
  void nobodyIsNotLookedUp() {
    assertThatCode(() -> guard().requireCanWrite(null)).doesNotThrowAnyException();
    assertThatCode(() -> guard().requireCanPublish(null)).doesNotThrowAnyException();
    verifyNoInteractions(users);
  }
}
