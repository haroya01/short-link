package com.example.short_link.link.access.presentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.short_link.common.exception.GuardUnavailableException;
import com.example.short_link.common.observability.OutcomeResolver;
import com.example.short_link.common.security.OperatorMarkerStore;
import com.example.short_link.customdomain.application.read.CustomDomainQueryService;
import com.example.short_link.link.access.application.LinkProtectionService;
import com.example.short_link.link.access.application.TurnstileProperties;
import com.example.short_link.link.access.application.TurnstileVerifier;
import com.example.short_link.link.access.application.write.PasswordUnlockUseCase;
import com.example.short_link.link.access.infrastructure.CloudflareTurnstileVerifier;
import com.example.short_link.link.access.infrastructure.LinkPasswordAttemptLimiter;
import com.example.short_link.link.application.dto.CachedLink;
import com.example.short_link.link.application.dto.CachedLinkFixture;
import com.example.short_link.link.application.read.LinkLookupQueryService;
import com.example.short_link.link.classifier.application.ClientAppClassifier;
import com.example.short_link.link.domain.LinkEntity;
import com.example.short_link.link.domain.LinkId;
import com.example.short_link.link.domain.ShortCode;
import com.example.short_link.link.exception.LinkErrorCode;
import com.example.short_link.link.exception.LinkException;
import com.example.short_link.link.redirect.application.LinkRedirectFlow;
import com.example.short_link.link.redirect.application.RedirectOutcome;
import com.example.short_link.link.redirect.application.RedirectVisit;
import com.example.short_link.link.redirect.presentation.helper.LinkHtmlRenderer;
import com.example.short_link.link.redirect.presentation.helper.VisitHandoff;
import jakarta.servlet.http.Cookie;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class PasswordUnlockControllerTest {

  private final LinkLookupQueryService lookup = mock(LinkLookupQueryService.class);
  private final LinkProtectionService protectionService = mock(LinkProtectionService.class);
  private final LinkRedirectFlow flow = mock(LinkRedirectFlow.class);
  // Turnstile unconfigured (empty secret) → verifier is a no-op, so the gate behaves as before.
  private final TurnstileProperties turnstile = new TurnstileProperties("", "");
  private final TurnstileVerifier turnstileVerifier = new CloudflareTurnstileVerifier(turnstile);
  private final LinkPasswordAttemptLimiter attemptLimiter = mock(LinkPasswordAttemptLimiter.class);
  private final OperatorMarkerStore operatorMarkers = mock(OperatorMarkerStore.class);
  private final PasswordUnlockController controller =
      new PasswordUnlockController(
          new PasswordUnlockUseCase(
              lookup,
              protectionService,
              attemptLimiter,
              flow,
              turnstileVerifier,
              mock(CustomDomainQueryService.class, invocation -> null)),
          turnstile,
          HTML,
          new VisitHandoff(new ClientAppClassifier(), HTML),
          operatorMarkers);

  private static final LinkHtmlRenderer HTML =
      new LinkHtmlRenderer(messageSource(), "https://kurl.test");

  private static MessageSource messageSource() {
    var ms = new ResourceBundleMessageSource();
    ms.setBasename("messages");
    ms.setDefaultEncoding("UTF-8");
    ms.setFallbackToSystemLocale(false);
    return ms;
  }

  private static final ShortCode CODE = new ShortCode("abc123");

  @BeforeEach
  void allowAttempts() {
    when(attemptLimiter.tryAttempt(any(), any())).thenReturn(true);
  }

  private MockHttpServletRequest request() {
    return new MockHttpServletRequest("POST", "/abc123");
  }

  private CachedLink cachedLink() {
    return CachedLinkFixture.link(new LinkId(1L), "https://dst").build();
  }

  @Test
  void wrongPasswordRendersPromptAndSetsPasswordRequiredOutcome() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(true);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(protectionService.checkPassword(entity, "bad")).thenReturn(false);

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "bad", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("password_required");
    verify(flow, never()).execute(any(), any(), any());
  }

  @Test
  void aGuessThatCannotBeCountedIsTurnedAwayWithA503PageAndRetryAfter() {
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(true);
    when(lookup.findActiveLink(CODE)).thenReturn(cachedLink());
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(attemptLimiter.tryAttempt(any(), any()))
        .thenThrow(new GuardUnavailableException(new QueryTimeoutException("Redis timed out")));
    MockHttpServletRequest req = request();

    ResponseEntity<?> response = controller.unlock(CODE, "good", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("30");
    assertThat(response.getHeaders().getContentType().toString()).startsWith("text/html");
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("unavailable");
    verify(protectionService, never()).checkPassword(any(), any());
    verify(flow, never()).execute(any(), any(), any());
  }

  @Test
  void correctPasswordRendersUnlockRevealWithDestination() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(true);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(protectionService.checkPassword(entity, "good")).thenReturn(true);
    when(flow.execute(any(), any(), any()))
        .thenReturn(new RedirectOutcome.Redirect(new CachedLink.Picked("https://dst", null)));

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "good", null, null, null, null, null, req);

    // 정답이면 곧장 302 가 아니라 kurl 잠금 해제 화면(200 HTML)을 주고 거기서 목적지로 보낸다.
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(new String((byte[]) response.getBody())).contains("https://dst");
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("redirect");
  }

  @Test
  void anUnlockFromAnOperatorsBrowserReachesTheFlowAsAnOperatorsVisit() {
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(true);
    when(lookup.findActiveLink(CODE)).thenReturn(cachedLink());
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(protectionService.checkPassword(entity, "good")).thenReturn(true);
    when(flow.execute(any(), any(), any()))
        .thenReturn(new RedirectOutcome.Redirect(new CachedLink.Picked("https://dst", null)));
    when(operatorMarkers.isValid("marker-in-the-cookie")).thenReturn(true);
    MockHttpServletRequest fromAnOperator = request();
    fromAnOperator.setCookies(new Cookie("kurl_op", "marker-in-the-cookie"));

    controller.unlock(CODE, "good", null, null, null, null, null, fromAnOperator);
    controller.unlock(CODE, "good", null, null, null, null, null, request());

    ArgumentCaptor<RedirectVisit> visits = ArgumentCaptor.forClass(RedirectVisit.class);
    verify(flow, times(2)).execute(any(), any(), visits.capture());
    assertThat(visits.getAllValues())
        .extracting(RedirectVisit::operator)
        .containsExactly(true, false);
  }

  @Test
  void entryWithoutPasswordSkipsCheckAndProceedsToFlow() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(false);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(flow.execute(any(), any(), any()))
        .thenReturn(new RedirectOutcome.Redirect(new CachedLink.Picked("https://dst", 42L)));

    MockHttpServletRequest req = request();
    ResponseEntity<?> response =
        controller.unlock(CODE, "ignored", "yt", null, "ref", "ua", "ko-KR", req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    verify(protectionService, never()).checkPassword(any(), any());
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("redirect");
  }

  @Test
  void blockedOutcomeSetsBlockedAttribute() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(false);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(flow.execute(any(), any(), any())).thenReturn(new RedirectOutcome.CountryBlocked());

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "x", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("blocked");
  }

  @Test
  void expiredOutcomeSetsExpiredAttribute() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(false);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(flow.execute(any(), any(), any()))
        .thenReturn(new RedirectOutcome.ExpiredWithMessage("Campaign closed"));

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "x", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("expired");
  }

  @Test
  void linkNotFoundFromEntityRendersNotFoundHtmlAndTagsOutcome() {
    CachedLink link = cachedLink();
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.empty());

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "x", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("not_found");
  }

  @Test
  void viewLimitRendersGoneHtmlAndTagsViewLimit() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(false);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(flow.execute(any(), any(), any()))
        .thenThrow(new LinkException(LinkErrorCode.LINK_VIEW_LIMIT_EXCEEDED, CODE));

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "x", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("view_limit");
  }

  @Test
  void linkExpiredRendersGoneHtmlAndTagsExpired() {
    CachedLink link = cachedLink();
    LinkEntity entity = mock(LinkEntity.class);
    when(entity.hasPassword()).thenReturn(false);
    when(lookup.findActiveLink(CODE)).thenReturn(link);
    when(lookup.findEntity(CODE)).thenReturn(Optional.of(entity));
    when(flow.execute(any(), any(), any()))
        .thenThrow(new LinkException(LinkErrorCode.LINK_EXPIRED, CODE));

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "x", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GONE);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("expired");
  }

  @Test
  void otherLinkExceptionTagsError() {
    when(lookup.findActiveLink(CODE))
        .thenThrow(new LinkException(LinkErrorCode.LINK_NOT_OWNED, CODE));

    MockHttpServletRequest req = request();
    assertThatThrownBy(() -> controller.unlock(CODE, "x", null, null, null, null, null, req))
        .isInstanceOf(LinkException.class);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("error");
  }

  @Test
  void lockedOutIpGets429WithoutCheckingPassword() {
    when(attemptLimiter.tryAttempt(any(), any())).thenReturn(false);

    MockHttpServletRequest req = request();
    ResponseEntity<?> response = controller.unlock(CODE, "x", null, null, null, null, null, req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(req.getAttribute(OutcomeResolver.ATTRIBUTE)).isEqualTo("locked_out");
    verify(protectionService, never()).checkPassword(any(), any());
    verify(lookup, never()).findActiveLink(any());
  }
}
