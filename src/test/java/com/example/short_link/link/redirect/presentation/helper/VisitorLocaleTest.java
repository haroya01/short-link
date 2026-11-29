package com.example.short_link.link.redirect.presentation.helper;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class VisitorLocaleTest {

  @Test
  void picksTheFirstSupportedLanguageByPreference() {
    assertThat(VisitorLocale.resolve("ja-JP,ja;q=0.9,en-US;q=0.8")).isEqualTo(Locale.JAPANESE);
    assertThat(VisitorLocale.resolve("ko-KR,ko;q=0.9")).isEqualTo(Locale.KOREAN);
    assertThat(VisitorLocale.resolve("fr-FR,fr;q=0.9,ja;q=0.8")).isEqualTo(Locale.JAPANESE);
    assertThat(VisitorLocale.resolve("vi-VN")).isEqualTo(Locale.of("vi"));
    assertThat(VisitorLocale.resolve("hi-IN,en;q=0.5")).isEqualTo(Locale.of("hi"));
  }

  @Test
  void fallsBackToEnglish() {
    assertThat(VisitorLocale.resolve(null)).isEqualTo(Locale.ENGLISH);
    assertThat(VisitorLocale.resolve("  ")).isEqualTo(Locale.ENGLISH);
    assertThat(VisitorLocale.resolve("zh-CN,zh;q=0.9")).isEqualTo(Locale.ENGLISH);
    assertThat(VisitorLocale.resolve("not a header;;;")).isEqualTo(Locale.ENGLISH);
  }

  @Test
  void theLanguageChosenOnTheWebComesBeforeTheBrowsersPreference() {
    assertThat(VisitorLocale.chosenOrPreferred("ko", "en-US,en;q=0.9")).isEqualTo(Locale.KOREAN);
    assertThat(VisitorLocale.chosenOrPreferred("ja", null)).isEqualTo(Locale.JAPANESE);
    assertThat(VisitorLocale.chosenOrPreferred("en", "ko-KR,ko;q=0.9")).isEqualTo(Locale.ENGLISH);
  }

  @Test
  void aChoiceThatIsNotOneOfOurLanguagesLeavesItToTheBrowser() {
    assertThat(VisitorLocale.chosenOrPreferred(null, "ko-KR,ko;q=0.9")).isEqualTo(Locale.KOREAN);
    assertThat(VisitorLocale.chosenOrPreferred("", "ko-KR")).isEqualTo(Locale.KOREAN);
    assertThat(VisitorLocale.chosenOrPreferred("de", "ja")).isEqualTo(Locale.JAPANESE);
    assertThat(VisitorLocale.chosenOrPreferred("KO", "ja")).isEqualTo(Locale.JAPANESE);
    assertThat(VisitorLocale.chosenOrPreferred("<script>", null)).isEqualTo(Locale.ENGLISH);
  }

  @Test
  void theChoiceIsReadFromTheWebsLanguageCookie() {
    MockHttpServletRequest chose = new MockHttpServletRequest();
    chose.setCookies(new Cookie("theme", "dark"), new Cookie("NEXT_LOCALE", "ko"));
    MockHttpServletRequest noCookies = new MockHttpServletRequest();

    assertThat(VisitorLocale.resolve(chose, "en-US,en;q=0.9")).isEqualTo(Locale.KOREAN);
    assertThat(VisitorLocale.resolve(noCookies, "ja")).isEqualTo(Locale.JAPANESE);
    assertThat(VisitorLocale.resolve(noCookies, null)).isEqualTo(Locale.ENGLISH);
  }
}
