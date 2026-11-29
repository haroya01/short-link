package com.example.short_link.link.redirect.presentation.helper;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.short_link.link.application.dto.CachedLink;
import com.example.short_link.link.domain.ShortCode;
import com.example.short_link.link.exception.LinkErrorCode;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class LinkHtmlRendererTest {

  private static final ShortCode CODE = ShortCode.of("abc123");
  private static final Locale KO = Locale.KOREAN;

  private static MessageSource messageSource() {
    var ms = new ResourceBundleMessageSource();
    ms.setBasename("messages");
    ms.setDefaultEncoding("UTF-8");
    ms.setFallbackToSystemLocale(false);
    return ms;
  }

  private final LinkHtmlRenderer renderer =
      new LinkHtmlRenderer(messageSource(), "https://kurl.test");

  @Test
  void passwordPrompt_withSiteKey_rendersTurnstileWidgetAndScript() {
    String html = renderer.passwordPrompt(KO, CODE, false, "0xSITEKEY");

    assertThat(html).contains("challenges.cloudflare.com/turnstile/v0/api.js");
    assertThat(html).contains("class=\"cf-turnstile\" data-sitekey=\"0xSITEKEY\"");
    assertThat(html).doesNotContain("비밀번호가 올바르지 않아요");
  }

  @Test
  void passwordPrompt_withoutSiteKey_omitsWidget() {
    String html = renderer.passwordPrompt(KO, CODE, false, null);

    assertThat(html).doesNotContain("cf-turnstile");
    assertThat(html).doesNotContain("turnstile/v0/api.js");
  }

  @Test
  void passwordPrompt_blankSiteKey_treatedAsAbsent() {
    String html = renderer.passwordPrompt(KO, CODE, false, "   ");

    assertThat(html).doesNotContain("cf-turnstile");
  }

  @Test
  void passwordPrompt_failed_showsError() {
    String html = renderer.passwordPrompt(KO, CODE, true, null);

    assertThat(html).contains("비밀번호가 올바르지 않아요");
    assertThat(html).contains("action=\"/abc123\"");
  }

  @Test
  void passwordPrompt_escapesSiteKey() {
    String html = renderer.passwordPrompt(KO, CODE, false, "a\"<b");

    assertThat(html).contains("a&quot;&lt;b");
    assertThat(html).doesNotContain("data-sitekey=\"a\"<b\"");
  }

  @Test
  void passwordPromptResponse_buildsHtmlResponseWithStatus() {
    ResponseEntity<byte[]> response =
        renderer.passwordPromptResponse(KO, HttpStatus.UNAUTHORIZED, CODE, true, "0xKEY");

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(response.getHeaders().getFirst("X-Robots-Tag")).isEqualTo("noindex, nofollow");
    String body = new String(response.getBody());
    assertThat(body).contains("cf-turnstile");
    assertThat(body).contains("비밀번호가 올바르지 않아요");
  }

  @Test
  void thePasswordPromptCountsAsPasswordRequiredAtAnyStatus() {
    assertThat(
            LinkRedirectSupport.classifyOutcome(
                renderer.passwordPromptResponse(KO, HttpStatus.OK, CODE, false, "0xKEY")))
        .isEqualTo("password_required");
    assertThat(
            LinkRedirectSupport.classifyOutcome(
                renderer.passwordPromptResponse(KO, HttpStatus.UNAUTHORIZED, CODE, true, "0xKEY")))
        .isEqualTo("password_required");
  }

  @Test
  void blockedAndExpiredPages_render() {
    assertThat(renderer.blockedPageResponse(KO).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    ResponseEntity<byte[]> expired = renderer.expiredPageResponse(KO, "만료된 캠페인 <link>");
    assertThat(expired.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(new String(expired.getBody())).contains("&lt;link&gt;");
  }

  @Test
  void expiredPage_blankMessage_usesDefaultCopy() {
    ResponseEntity<byte[]> expired = renderer.expiredPageResponse(KO, null);
    assertThat(expired.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(new String(expired.getBody())).contains("만료");
  }

  @Test
  void viewLimitPage_isGone_withReason() {
    ResponseEntity<byte[]> r = renderer.viewLimitPageResponse(KO);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(new String(r.getBody())).contains("조회 한도");
  }

  @Test
  void disabledLink_isGone_andPointsToTheReportPage() {
    ResponseEntity<byte[]> r = renderer.visitorErrorPage(KO, LinkErrorCode.LINK_DISABLED);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(new String(r.getBody(), StandardCharsets.UTF_8))
        .contains("꺼진 링크")
        .contains("kurl.me/ko/report");
  }

  @Test
  void notFoundPage_is404() {
    assertThat(renderer.notFoundPageResponse(KO).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void aMissingLinkLeadsToTheKurlHomeInTheLanguageOfThePage() {
    assertThat(notFound(renderer, KO))
        .contains("</p><a class=\"stay\" href=\"https://kurl.test/ko\">kurl 홈으로</a></main>");
    assertThat(notFound(renderer, Locale.ENGLISH))
        .contains("<a class=\"stay\" href=\"https://kurl.test/en\">Go to kurl</a>");
    assertThat(notFound(renderer, Locale.JAPANESE))
        .contains("<a class=\"stay\" href=\"https://kurl.test/ja\">kurl ホームへ</a>");
    assertThat(notFound(renderer, Locale.of("vi")))
        .contains("<a class=\"stay\" href=\"https://kurl.test/vi\">Đến trang chủ kurl</a>");
    assertThat(notFound(renderer, Locale.of("hi")))
        .contains("<a class=\"stay\" href=\"https://kurl.test/hi\">kurl के होम पर जाएँ</a>");
  }

  @Test
  void theHomeAddressIsJoinedWithOneSlashHoweverItIsConfigured() {
    LinkHtmlRenderer trailing = new LinkHtmlRenderer(messageSource(), "https://kurl.test/");

    assertThat(notFound(trailing, KO)).contains("href=\"https://kurl.test/ko\"");
  }

  @Test
  void onlyTheMissingLinkPageCarriesTheHomeLink() {
    for (LinkErrorCode other :
        List.of(
            LinkErrorCode.LINK_EXPIRED,
            LinkErrorCode.LINK_VIEW_LIMIT_EXCEEDED,
            LinkErrorCode.LINK_DISABLED)) {
      assertThat(new String(renderer.visitorErrorPage(KO, other).getBody(), StandardCharsets.UTF_8))
          .doesNotContain("<a ");
    }
  }

  private static String notFound(LinkHtmlRenderer renderer, Locale locale) {
    return new String(
        renderer.visitorErrorPage(locale, LinkErrorCode.LINK_NOT_FOUND).getBody(),
        StandardCharsets.UTF_8);
  }

  @Test
  void aWrongPasswordMarksOnlyTheFieldAndTiesTheErrorToIt() {
    String failed = renderer.passwordPrompt(KO, CODE, true, null);
    assertThat(failed).contains("<div class=\"row field miss\">");
    assertThat(failed).contains("aria-invalid=\"true\" aria-describedby=\"err\"");
    assertThat(failed).contains("<p class=\"err\" id=\"err\">비밀번호가 올바르지 않아요.</p>");
    assertThat(failed).contains("<main class=\"still\">");

    String fresh = renderer.passwordPrompt(KO, CODE, false, null);
    assertThat(fresh).contains("<div class=\"row field\">");
    assertThat(fresh)
        .doesNotContain("field miss")
        .doesNotContain("aria-invalid")
        .doesNotContain("class=\"err\"");
    assertThat(fresh).contains("<main>");
  }

  @Test
  void thePasswordFieldIsLabelledAndSubmitsFromTheLine() {
    String html = renderer.passwordPrompt(KO, CODE, false, null);
    assertThat(html).contains("<label class=\"sr\" for=\"pw\">비밀번호</label>");
    assertThat(html).contains("placeholder=\"비밀번호\"");
    assertThat(html)
        .contains("<button type=\"submit\">열기<span aria-hidden=\"true\">→</span></button></div>");
  }

  @Test
  void unlockedPage_animatesAndForwardsToEscapedDestination() {
    ResponseEntity<byte[]> r = renderer.unlockedPageResponse(KO, "https://example.com/a?b=1&c=2");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    String body = new String(r.getBody());
    assertThat(body).contains("http-equiv=\"refresh\"");
    assertThat(body).contains("data-u=\"https://example.com/a?b=1&amp;c=2\"");
    assertThat(body).contains("<span class=\"line\"></span>");
    assertThat(body).contains("<main class=\"still\">");
  }

  @Test
  void reducedMotionStopsEveryMotionAndLeavesTheLineDrawn() {
    String html = renderer.unlockedPage(KO, "https://example.com");
    assertThat(html)
        .contains(
            "@media(prefers-reduced-motion:reduce){*,::before,::after{animation:none!important;"
                + "transition:none!important}}");
    String line = html.substring(html.indexOf(".line{"), html.indexOf("}", html.indexOf(".line{")));
    assertThat(line).doesNotContain("scaleX(0)").contains("backwards");
  }

  @Test
  void greenIsOnlyTheMarkAndTheLineThatOpensALink() {
    String html = renderer.unlockedPage(KO, "https://example.com");
    String style = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
    List<String> green =
        java.util.regex.Pattern.compile("([^{}]+)\\{[^{}]*var\\(--green\\)[^{}]*\\}")
            .matcher(style)
            .results()
            .map(m -> m.group(1).trim())
            .toList();
    assertThat(green).containsExactlyInAnyOrder(".mark", ".line");
    assertThat(style).contains(".splash .line{background:var(--muted)");
  }

  @Test
  void unlockedPage_escapesScriptInjectionInDestination() {
    String evil = "https://x/\"></script><script>alert(1)</script>";
    String body = new String(renderer.unlockedPageResponse(KO, evil).getBody());
    assertThat(body).doesNotContain("<script>alert(1)</script>");
    assertThat(body).contains("&lt;script&gt;");
  }

  @Test
  void aVisitorPageNeverWritesAnAddressThatIsNotTheWeb() {
    String script = "javascript:alert(document.cookie)";
    String unlocked = new String(renderer.unlockedPageResponse(KO, script).getBody());
    String splash =
        new String(
            renderer
                .splashPageResponse(
                    KO, new CachedLink.Splash("hi", 2, "go", "data:text/html,x"), script, script)
                .getBody());
    String handoff =
        new String(renderer.inAppHandoffPageResponse(KO, "vbscript:x", script).getBody());

    for (String body : List.of(unlocked, splash, handoff)) {
      assertThat(body)
          .doesNotContain("javascript:")
          .doesNotContain("data:text")
          .doesNotContain("vbscript:")
          .contains("data-u=\"\"");
    }
    assertThat(unlocked).doesNotContain("http-equiv=\"refresh\"");
    assertThat(splash)
        .doesNotContain("class=\"btn\"")
        .doesNotContain("class=\"go\"")
        .doesNotContain("class=\"stay\"");
    assertThat(handoff).doesNotContain("class=\"stay\"");
  }

  @Test
  void visitorErrorPage_mapsVisitorCodes_elseNull() {
    assertThat(
            renderer.visitorErrorPage(KO, LinkErrorCode.LINK_VIEW_LIMIT_EXCEEDED).getStatusCode())
        .isEqualTo(HttpStatus.GONE);
    assertThat(renderer.visitorErrorPage(KO, LinkErrorCode.LINK_NOT_FOUND).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(renderer.visitorErrorPage(KO, LinkErrorCode.LINK_EXPIRED).getStatusCode())
        .isEqualTo(HttpStatus.GONE);
    assertThat(renderer.visitorErrorPage(KO, LinkErrorCode.LINK_NOT_OWNED)).isNull();
  }

  @Test
  void passwordPrompt_speaksTheVisitorsLanguage() {
    String html = renderer.passwordPrompt(Locale.JAPANESE, CODE, true, null);

    assertThat(html).contains("<html lang=\"ja\">");
    assertThat(html).contains("パスワードが必要なリンク");
    assertThat(html).contains("パスワードが正しくありません");
    assertThat(html).contains(">開く<span aria-hidden=\"true\">→</span></button>");
    assertThat(html).doesNotContain("비밀번호");
  }

  @Test
  void pagesUseEnglishWhenTheLanguageIsNotSupported() {
    String body = new String(renderer.notFoundPageResponse(Locale.ENGLISH).getBody());

    assertThat(body).contains("<html lang=\"en\">");
    assertThat(body).contains("Link not found");
  }

  @Test
  void anUnavailablePageAsksTheVisitorToComeBackAfterRetryAfter() {
    ResponseEntity<byte[]> page = renderer.unavailablePageResponse(KO);

    assertThat(page.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(page.getHeaders().getFirst("Retry-After")).isEqualTo("30");
    assertThat(new String(page.getBody(), StandardCharsets.UTF_8))
        .contains("<h1>잠시 뒤 다시 열어 주세요</h1>");
  }

  @Test
  void unlockedPage_keepsTheBrandBoldInEveryLanguage() {
    for (Locale locale :
        List.of(KO, Locale.ENGLISH, Locale.JAPANESE, Locale.of("vi"), Locale.of("hi"))) {
      String body =
          new String(renderer.unlockedPageResponse(locale, "https://example.com").getBody());
      assertThat(body).contains("<b>kurl</b>");
      assertThat(body).doesNotContain("\u0000");
    }
  }

  @Test
  void splashShowsTheOwnersWordsSafelyAndCountsDown() {
    String body =
        new String(
            renderer
                .splashPageResponse(
                    KO,
                    new CachedLink.Splash("쿠폰 <SPRING20>", 2, "앱 받기", "https://kurl.me/app1"),
                    "https://dest.example.com/?a=1&b=2",
                    null)
                .getBody());

    assertThat(body).contains("<p class=\"msg\">쿠폰 &lt;SPRING20&gt;</p>");
    assertThat(body).contains("<a class=\"btn\" href=\"https://kurl.me/app1\">앱 받기</a>");
    assertThat(body).contains("data-u=\"https://dest.example.com/?a=1&amp;b=2\"");
    assertThat(body).contains("<span id=\"n\">2</span>초 후 자동으로 이동해요");
    assertThat(body).contains("<span class=\"line\" style=\"animation-duration:2s\"></span>");
    assertThat(body).contains("document.querySelector('.line')");
    assertThat(body).doesNotContain("class=\"stay\"");
  }

  @Test
  void splashWithoutAButtonStillOffersToContinue() {
    String body =
        new String(
            renderer
                .splashPageResponse(
                    Locale.JAPANESE,
                    new CachedLink.Splash("お知らせ", 3, null, null),
                    "kakaotalk://web/openExternal?url=x",
                    "https://dest.example.com/")
                .getBody());

    assertThat(body).doesNotContain("class=\"btn\"");
    assertThat(body).contains("今すぐ移動");
    assertThat(body).contains("<a class=\"stay\" href=\"https://dest.example.com/\">");
  }

  @Test
  void notYetOpenPageShowsTheTimeForTheVisitorsClock() {
    VisitPage page =
        renderer.notYetOpenPageResponse(
            Locale.JAPANESE, java.time.Instant.parse("2026-10-01T01:00:00Z"));
    String body = new String(page.getBody());

    assertThat(page.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(page.outcome()).isEqualTo("not_open");
    assertThat(body).contains("まだ公開前のリンクです");
    assertThat(body)
        .contains(
            "<time id=\"t\" datetime=\"2026-10-01T01:00:00Z\">2026-10-01 01:00 UTC</time>に公開されます。");
    assertThat(body).contains("location.reload()");
  }

  @Test
  void responsesVaryByLanguage() {
    assertThat(renderer.notFoundPageResponse(KO).getHeaders().getFirst("Vary"))
        .isEqualTo("Accept-Language, Cookie");
  }

  @Test
  void aVisitorPageIsServedAsUtf8HtmlOfItsExactLength() {
    ResponseEntity<byte[]> response = renderer.notFoundPageResponse(KO);

    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.parseMediaType("text/html; charset=utf-8"));
    assertThat(response.getHeaders().getContentLength()).isEqualTo(response.getBody().length);
  }

  @Test
  void everyVisitorPageCarriesTheMarkInTheWebLogosGeometry() {
    String body = new String(renderer.notFoundPageResponse(KO).getBody(), StandardCharsets.UTF_8);

    assertThat(body)
        .contains(
            "<svg class=\"mark\" viewBox=\"0 0 28 18\"",
            "<rect x=\"6\" y=\"1\" width=\"20\" height=\"3.4\" rx=\"1.0\"/>",
            "<rect x=\"0\" y=\"7.3\" width=\"28\" height=\"3.4\" rx=\"1.0\"/>",
            "<rect x=\"9\" y=\"13.6\" width=\"17\" height=\"3.4\" rx=\"1.0\"/>");
  }

  @Test
  void everyLanguageTranslatesEveryVisitorMessage() throws IOException {
    Set<String> english = visitorKeys("messages.properties");
    assertThat(english).isNotEmpty();
    for (String file :
        List.of(
            "messages_ko.properties",
            "messages_ja.properties",
            "messages_vi.properties",
            "messages_hi.properties")) {
      assertThat(visitorKeys(file)).as(file).isEqualTo(english);
    }
  }

  private static Set<String> visitorKeys(String file) throws IOException {
    Properties props = new Properties();
    try (var in = LinkHtmlRendererTest.class.getClassLoader().getResourceAsStream(file)) {
      props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
    }
    return props.stringPropertyNames().stream()
        .filter(k -> k.startsWith("visitor."))
        .collect(Collectors.toSet());
  }

  @Test
  void aGoneDestinationShowsItsAddressAndALinkToOpenItAnyway() {
    VisitPage page =
        renderer.deadDestinationPageResponse(KO, "https://pepefc2.onamarudsi/?a=1&b=<2>");
    String html = new String(page.getBody(), StandardCharsets.UTF_8);

    assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(page.outcome()).isEqualTo("dead_destination");
    assertThat(html)
        .contains("<h1>이 링크의 목적지가 지금 열리지 않아요</h1>")
        .contains("<p class=\"url\">https://pepefc2.onamarudsi/?a=1&amp;b=&lt;2&gt;</p>")
        .contains(
            "<a class=\"go\" href=\"https://pepefc2.onamarudsi/?a=1&amp;b=&lt;2&gt;\""
                + " rel=\"nofollow noopener\">그래도 열기")
        .doesNotContain("<2>");
  }

  @Test
  void aGoneDestinationIsWordedForTheVisitorsLanguage() {
    String html =
        new String(
            renderer
                .deadDestinationPageResponse(Locale.JAPANESE, "https://gone.example/")
                .getBody(),
            StandardCharsets.UTF_8);

    assertThat(html).contains("lang=\"ja\"").contains("このリンクの移動先が今は開けません");
  }

  @Test
  void anAddressThatIsNotAWebPageGetsNoOpenLink() {
    String html = renderer.deadDestinationPage(KO, "javascript:alert(1)");

    assertThat(html).doesNotContain("class=\"go\"").contains("javascript:alert(1)");
  }
}
