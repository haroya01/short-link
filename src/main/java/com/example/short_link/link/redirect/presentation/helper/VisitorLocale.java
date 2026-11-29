package com.example.short_link.link.redirect.presentation.helper;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import org.springframework.web.util.WebUtils;

public final class VisitorLocale {

  // The web app on the same host writes the language a person picked into this cookie.
  static final String CHOSEN_LANGUAGE_COOKIE = "NEXT_LOCALE";

  private static final List<Locale> SUPPORTED =
      List.of(
          Locale.KOREAN,
          Locale.ENGLISH,
          Locale.JAPANESE,
          Locale.forLanguageTag("vi"),
          Locale.forLanguageTag("hi"));

  private VisitorLocale() {}

  public static Locale resolve(HttpServletRequest request, String acceptLanguage) {
    Cookie chosen = WebUtils.getCookie(request, CHOSEN_LANGUAGE_COOKIE);
    return chosenOrPreferred(chosen == null ? null : chosen.getValue(), acceptLanguage);
  }

  static Locale chosenOrPreferred(String chosenLanguage, String acceptLanguage) {
    for (Locale supported : SUPPORTED) {
      if (supported.getLanguage().equals(chosenLanguage)) {
        return supported;
      }
    }
    return resolve(acceptLanguage);
  }

  public static Locale resolve(String acceptLanguage) {
    if (acceptLanguage == null || acceptLanguage.isBlank()) {
      return Locale.ENGLISH;
    }
    try {
      Locale match = Locale.lookup(Locale.LanguageRange.parse(acceptLanguage), SUPPORTED);
      return match == null ? Locale.ENGLISH : match;
    } catch (IllegalArgumentException e) {
      return Locale.ENGLISH;
    }
  }
}
