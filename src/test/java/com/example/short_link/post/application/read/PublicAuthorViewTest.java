package com.example.short_link.post.application.read;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.user.application.read.UserSummary;
import org.junit.jupiter.api.Test;

class PublicAuthorViewTest {

  @Test
  void anAuthorCarriesTheAccountsBannerBesideItsAvatar() {
    UserSummary mina =
        new UserSummary(
            9L, "mina", "Mina", "https://cdn/a.png", "writes", "ko", "https://cdn/b.png");

    assertThat(PublicAuthorView.from(mina))
        .isEqualTo(
            new PublicAuthorView(
                9L, "mina", "writes", "https://cdn/a.png", "Mina", "https://cdn/b.png"));
    assertThat(
            PublicAuthorView.from(
                    new UserSummary(9L, "mina", "Mina", "https://cdn/a.png", "writes", "ko", null))
                .bannerUrl())
        .isNull();
  }

  @Test
  void anAuthorMadeWithoutABannerHasNone() {
    assertThat(new PublicAuthorView(9L, "mina", null, null).bannerUrl()).isNull();
    assertThat(new PublicAuthorView(9L, "mina", null, null, "Mina").bannerUrl()).isNull();
  }
}
