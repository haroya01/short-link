package com.example.short_link.post.presentation;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.short_link.user.domain.UserEntity;
import com.example.short_link.user.domain.repository.UserRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@Tag("integration")
class PublicProfilePostsBannerIntegrationTest {

  private static final String BANNER = "https://cdn.example/banners/b.png";

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;

  private UserEntity account() {
    String name = "b" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    UserEntity user = new UserEntity(name + "@example.com", "google", name);
    user.claimUsername(name);
    user.updateAvatar("https://cdn.example/avatars/a.png", "avatars/a");
    user.updateBanner(BANNER, "banners/b");
    return users.save(user);
  }

  private static String posts(UserEntity user) {
    return "/api/v1/public/profiles/" + user.getUsername() + "/posts";
  }

  @Test
  void theAuthorOfAProfilesPostsCarriesTheBannerItsCardShows() throws Exception {
    UserEntity mina = account();

    mvc.perform(get(posts(mina)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.author.id").value(mina.getId()))
        .andExpect(jsonPath("$.author.username").value(mina.getUsername()))
        .andExpect(jsonPath("$.author.avatarUrl").value("https://cdn.example/avatars/a.png"))
        .andExpect(jsonPath("$.author.bannerUrl").value(BANNER));
    mvc.perform(get("/api/v1/public/profiles/" + mina.getUsername()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.bannerUrl").value(BANNER));
  }

  @Test
  void anAccountThatTookItsBannerDownOrNeverHadOneHasNull() throws Exception {
    UserEntity mina = account();
    mina.updateBanner(null, null);
    users.save(mina);

    mvc.perform(get(posts(mina)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.author").exists())
        .andExpect(jsonPath("$.author.bannerUrl").value((Object) null));
  }

  @Test
  void aDeletedAccountHasNoAuthorToShowAndASuspendedOneShowsWhatItsCardDoes() throws Exception {
    UserEntity gone = account();
    gone.softDelete();
    users.save(gone);
    UserEntity held = account();
    held.suspend(Instant.now().plusSeconds(3_600));
    users.save(held);

    mvc.perform(get(posts(gone))).andExpect(status().isNotFound());
    mvc.perform(get(posts(held)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.author.bannerUrl").value(BANNER));
    mvc.perform(get("/api/v1/public/profiles/" + held.getUsername()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.bannerUrl").value(BANNER));
  }
}
