package com.example.short_link.link.redirect.presentation;

import com.example.short_link.common.observability.OutcomeResolver;
import com.example.short_link.common.security.BlockedDomainChecker;
import com.example.short_link.common.security.OperatorMarkerStore;
import com.example.short_link.customdomain.application.read.CustomDomainQueryService;
import com.example.short_link.link.access.application.TurnstileProperties;
import com.example.short_link.link.application.ShortLinkUrlBuilder;
import com.example.short_link.link.application.dto.CachedLink;
import com.example.short_link.link.application.read.LinkLookupQueryService;
import com.example.short_link.link.domain.LinkEntity;
import com.example.short_link.link.domain.ShortCode;
import com.example.short_link.link.exception.LinkErrorCode;
import com.example.short_link.link.exception.LinkException;
import com.example.short_link.link.redirect.application.LinkPreviewCrawlerDetector;
import com.example.short_link.link.redirect.application.LinkRedirectFlow;
import com.example.short_link.link.redirect.application.RedirectOutcome;
import com.example.short_link.link.redirect.presentation.helper.LinkHtmlRenderer;
import com.example.short_link.link.redirect.presentation.helper.LinkPreviewRenderer;
import com.example.short_link.link.redirect.presentation.helper.LinkRedirectSupport;
import com.example.short_link.link.redirect.presentation.helper.VisitHandoff;
import com.example.short_link.link.redirect.presentation.helper.VisitorLocale;
import com.example.short_link.link.stats.application.ClickContext;
import com.example.short_link.link.stats.application.ClickRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RedirectController {

  private final LinkLookupQueryService lookup;
  private final LinkRedirectFlow flow;
  private final ClickRecorder clickRecorder;
  private final LinkPreviewCrawlerDetector crawlerDetector;
  private final LinkPreviewRenderer previewRenderer;
  private final ShortLinkUrlBuilder urlBuilder;
  private final MeterRegistry meterRegistry;
  private final CustomDomainQueryService customDomainService;
  private final TurnstileProperties turnstile;
  private final BlockedDomainChecker blockedDomainChecker;
  private final LinkHtmlRenderer html;
  private final VisitHandoff handoff;
  private final OperatorMarkerStore operatorMarkers;
  private final Clock clock;

  @GetMapping({"/{shortCode:[0-9A-Za-z]{3,16}}", "/{shortCode:[0-9A-Za-z]{3,16}}/"})
  public ResponseEntity<?> redirect(
      @PathVariable ShortCode shortCode,
      @RequestParam(value = "src", required = false) String src,
      @RequestParam(value = "post", required = false) Long post,
      @RequestHeader(value = "Referer", required = false) String referrer,
      @RequestHeader(value = "User-Agent", required = false) String userAgent,
      @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage,
      HttpServletRequest req) {
    Timer.Sample sample = Timer.start(meterRegistry);
    String outcome = "error";
    Locale locale = VisitorLocale.resolve(req, acceptLanguage);
    try {
      ResponseEntity<?> response =
          handleRedirect(shortCode, src, post, referrer, userAgent, acceptLanguage, locale, req);
      outcome = LinkRedirectSupport.classifyOutcome(response);
      return response;
    } catch (LinkException e) {
      outcome =
          switch (e.errorCode()) {
            case LINK_NOT_FOUND -> "not_found";
            case LINK_EXPIRED -> "expired";
            case LINK_VIEW_LIMIT_EXCEEDED -> "view_limit";
            case LINK_DISABLED -> "disabled";
            default -> "error";
          };
      // 방문자가 연 링크 — 만료·한도초과·없음은 JSON 대신 브랜드 HTML 페이지로 보여준다.
      ResponseEntity<byte[]> page = html.visitorErrorPage(locale, e.errorCode());
      if (page != null) {
        return page;
      }
      throw e;
    } finally {
      sample.stop(meterRegistry.timer("redirect.latency", "outcome", outcome));
      req.setAttribute(OutcomeResolver.ATTRIBUTE, outcome);
    }
  }

  private ResponseEntity<?> handleRedirect(
      ShortCode shortCode,
      String src,
      Long post,
      String referrer,
      String userAgent,
      String acceptLanguage,
      Locale locale,
      HttpServletRequest req) {
    CachedLink link;
    try {
      link = lookup.findActiveLink(shortCode);
    } catch (LinkException e) {
      if (e.errorCode() == LinkErrorCode.LINK_EXPIRED) {
        Optional<ResponseEntity<?>> ended = endedLinkPage(shortCode, req, locale);
        if (ended.isPresent()) {
          return ended.get();
        }
      }
      throw e;
    }
    // Match the inbound Host owner before exposing a link on a custom domain.
    if (servesAnotherOwner(req, link.userId())) {
      throw new LinkException(LinkErrorCode.LINK_NOT_FOUND, shortCode);
    }
    // 크롤러는 지오·AB 선택 맥락이 없으므로 활성 목적지 하나라도 차단되면 미리보기도 막는다.
    if (anyDestinationBlocked(link)) {
      meterRegistry.counter("redirect.domain_blocked").increment();
      return html.domainBlockedPageResponse(locale);
    }
    // 공개 전에는 비밀번호도 묻지 않고, 미리보기 카드에도 목적지를 싣지 않는다.
    if (link.visitOptions().opensLaterThan(clock.instant())) {
      String crawler = crawlerDetector.crawlerName(userAgent);
      if (crawler != null) {
        return handlePreview(
            shortCode,
            link,
            lookup.findEntity(shortCode).orElse(null),
            referrer,
            userAgent,
            acceptLanguage,
            src,
            crawler,
            req,
            link.passwordRequired() || link.limitsVisitors()
                ? LinkPreviewRenderer.Scope.KURL_CARD_ONLY
                : LinkPreviewRenderer.Scope.WITHOUT_DESTINATION_URL);
      }
      return html.notYetOpenPageResponse(locale, link.visitOptions().opensAt());
    }
    // 비밀번호 검사는 크롤러 분기보다 먼저 해야 스푸핑된 UA가 목적지를 노출하지 못한다.
    if (link.passwordRequired()) {
      return html.passwordPromptResponse(
          locale, HttpStatus.OK, shortCode, false, turnstile.siteKey());
    }
    String crawlerLabel = crawlerDetector.crawlerName(userAgent);
    if (crawlerLabel != null) {
      LinkEntity entity = lookup.findEntity(shortCode).orElse(null);
      if (!link.limitsVisitors()) {
        return handlePreview(
            shortCode,
            link,
            entity,
            referrer,
            userAgent,
            acceptLanguage,
            src,
            crawlerLabel,
            req,
            LinkPreviewRenderer.Scope.DESTINATION);
      }
      Optional<RedirectOutcome> refused =
          flow.refuseCrawler(link, entity, LinkRedirectSupport.clientIp(req));
      if (refused.isPresent()) {
        return render(refused.get(), userAgent, locale);
      }
      return handlePreview(
          shortCode,
          link,
          entity,
          referrer,
          userAgent,
          acceptLanguage,
          src,
          crawlerLabel,
          req,
          LinkPreviewRenderer.Scope.KURL_CARD_ONLY);
    }
    return render(
        flow.execute(
            link,
            null,
            LinkRedirectSupport.visit(
                referrer, userAgent, acceptLanguage, src, post, req, operatorMarkers)),
        userAgent,
        locale);
  }

  private Optional<ResponseEntity<?>> endedLinkPage(
      ShortCode shortCode, HttpServletRequest req, Locale locale) {
    LinkEntity expired = lookup.findEntity(shortCode).orElse(null);
    if (expired == null
        || (expired.getExpiredRedirectUrl() == null && expired.getExpiredMessage() == null)) {
      return Optional.empty();
    }
    if (servesAnotherOwner(req, expired.getUserId())) {
      throw new LinkException(LinkErrorCode.LINK_NOT_FOUND, shortCode);
    }
    if (expired.getExpiredRedirectUrl() != null) {
      return Optional.of(afterExpiry(expired, locale));
    }
    return Optional.of(html.expiredPageResponse(locale, expired.getExpiredMessage()));
  }

  private boolean servesAnotherOwner(HttpServletRequest req, Long ownerId) {
    Long customOwner = customDomainService.resolveOwner(req.getHeader("Host"));
    return customOwner != null && !customOwner.equals(ownerId);
  }

  private ResponseEntity<?> afterExpiry(LinkEntity expired, Locale locale) {
    if (blockedDomainChecker.isBlocked(expired.getExpiredRedirectUrl())) {
      meterRegistry.counter("redirect.domain_blocked").increment();
      return html.domainBlockedPageResponse(locale);
    }
    return handoff.afterExpiry(expired.getExpiredRedirectUrl());
  }

  private boolean anyDestinationBlocked(CachedLink link) {
    if (blockedDomainChecker.isBlocked(link.originalUrl())) {
      return true;
    }
    for (CachedLink.Variant variant : link.variants()) {
      if (variant.enabled() && blockedDomainChecker.isBlocked(variant.url())) {
        return true;
      }
    }
    return false;
  }

  private ResponseEntity<?> render(RedirectOutcome outcome, String userAgent, Locale locale) {
    return switch (outcome) {
      case RedirectOutcome.Redirect r -> handoff.redirect(r, userAgent, locale);
      case RedirectOutcome.CountryBlocked b -> html.blockedPageResponse(locale);
      case RedirectOutcome.DomainBlocked db -> html.domainBlockedPageResponse(locale);
      case RedirectOutcome.ExpiredWithMessage em -> html.expiredPageResponse(locale, em.message());
      case RedirectOutcome.NotYetOpen n -> html.notYetOpenPageResponse(locale, n.opensAt());
      case RedirectOutcome.PrefetchDeclined pd -> handoff.prefetchDeclined();
      case RedirectOutcome.DeadDestination dd -> html.deadDestinationPageResponse(locale, dd.url());
      case RedirectOutcome.PasswordRequired pr ->
          throw new IllegalStateException(
              "PasswordRequired decided at controller before flow.execute()");
    };
  }

  private ResponseEntity<?> handlePreview(
      ShortCode shortCode,
      CachedLink link,
      LinkEntity entity,
      String referrer,
      String userAgent,
      String acceptLanguage,
      String src,
      String crawlerLabel,
      HttpServletRequest req,
      LinkPreviewRenderer.Scope scope) {
    meterRegistry.counter("short_link.preview").increment();
    clickRecorder.recordPreview(
        ClickContext.of(
                link.linkId(),
                link.originalUrl(),
                referrer,
                userAgent,
                LinkRedirectSupport.clientIp(req),
                acceptLanguage)
            .withSourceChannel(src)
            .withFetchSite(LinkRedirectSupport.fetchSite(req)),
        crawlerLabel);
    boolean revealDestination = scope == LinkPreviewRenderer.Scope.DESTINATION;
    if (entity == null && !revealDestination) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }
    if (entity == null) {
      return ResponseEntity.status(HttpStatus.FOUND)
          .location(URI.create(link.originalUrl()))
          .header("X-Robots-Tag", "noindex, nofollow")
          .build();
    }
    Long clicks =
        link.showsClickCount(Instant.now()) ? lookup.countHumanClicks(link.linkId()) : null;
    String html = previewRenderer.render(entity, urlBuilder.build(shortCode), clicks, scope);
    byte[] body = html.getBytes(StandardCharsets.UTF_8);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType("text/html; charset=utf-8"))
        .contentLength(body.length)
        .header(HttpHeaders.CACHE_CONTROL, "public, max-age=300")
        .header("X-Robots-Tag", "noindex, nofollow")
        .body(body);
  }
}
