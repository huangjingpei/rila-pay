package com.graddu.rilapay;

import com.graddu.rilapay.api.CallbackGuard;
import com.graddu.rilapay.api.RateLimitFilter;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.QpsLimiter;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.repository.AlertRecordRepository;
import com.graddu.rilapay.domain.service.AlertService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 限流 / 回调来源校验的单元测试：不起 Spring 上下文，直接验证阈值与判定逻辑。
 */
class SecurityGuardTest {

    // ------------------------------------------------------------------ 限流
    @Test
    void qpsLimiterRejectsBeyondThresholdWithinOneSecond() {
        QpsLimiter limiter = new QpsLimiter(3);
        assertThat(limiter.tryAcquire("ip-a")).isTrue();
        assertThat(limiter.tryAcquire("ip-a")).isTrue();
        assertThat(limiter.tryAcquire("ip-a")).isTrue();
        assertThat(limiter.tryAcquire("ip-a")).as("同一秒第 4 个请求必须被拒").isFalse();
        assertThat(limiter.tryAcquire("ip-b")).as("不同 key 互不影响").isTrue();
    }

    @Test
    void rateLimitFilterReturns429WithRetryAfter() throws Exception {
        RilapayProperties properties = new RilapayProperties();
        properties.getLimit().setIpQps(2);
        properties.getLimit().setUserQps(100);
        RateLimitFilter filter = new RateLimitFilter(properties);

        for (int i = 0; i < 2; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("GET", "/v1/payments/X"), response, new MockFilterChain());
            assertThat(response.getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse rejected = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/v1/payments/X"), rejected, new MockFilterChain());
        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(rejected.getHeader("Retry-After")).isNotNull();
        assertThat(Json.parseObject(rejected.getContentAsString()).get("code").getAsString())
                .isEqualTo(ApiCode.RATE_LIMITED.code());
    }

    @Test
    void rateLimitFilterIgnoresCallbackAndOpsPaths() throws Exception {
        RilapayProperties properties = new RilapayProperties();
        properties.getLimit().setIpQps(1);
        RateLimitFilter filter = new RateLimitFilter(properties);
        for (int i = 0; i < 3; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("POST", "/v1/notify/wechat"), response, new MockFilterChain());
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    // ------------------------------------------------------- 回调来源 IP 白名单
    @Test
    void callbackGuardAcceptsExactAndCidrWhitelistEntries() {
        RilapayProperties properties = new RilapayProperties();
        properties.getSecurity().setNotifyIpWhitelist(List.of("127.0.0.1", "203.0.113.0/24"));
        CallbackGuard guard = new CallbackGuard(properties, alertService());

        assertThatCode(() -> guard.verifySource("127.0.0.1", "WECHAT")).doesNotThrowAnyException();
        assertThatCode(() -> guard.verifySource("203.0.113.77", "WECHAT")).doesNotThrowAnyException();
    }

    @Test
    void callbackGuardRejectsIpOutsideWhitelist() {
        RilapayProperties properties = new RilapayProperties();
        properties.getSecurity().setNotifyIpWhitelist(List.of("203.0.113.0/24"));
        CallbackGuard guard = new CallbackGuard(properties, alertService());

        assertThatThrownBy(() -> guard.verifySource("198.51.100.9", "WECHAT"))
                .hasMessageContaining("白名单");
        assertThat(CallbackGuard.matches(List.of("203.0.113.0/24"), "203.0.114.1")).isFalse();
        assertThat(CallbackGuard.matches(List.of("203.0.113.0/24"), "203.0.113.255")).isTrue();
    }

    @Test
    void callbackGuardDoesNotSilentlyPassWhenWhitelistMissing() {
        RilapayProperties properties = new RilapayProperties();
        AlertService mockAlert = mock(AlertService.class);
        CallbackGuard guard = new CallbackGuard(properties, mockAlert);
        // 不拦截（避免 mock 联调整体不可用），但必须写告警
        guard.verifySource("198.51.100.9", "WECHAT");
        org.mockito.Mockito.verify(mockAlert).alertOnce(
                org.mockito.ArgumentMatchers.eq(CallbackGuard.ALERT_TYPE_MISSING),
                org.mockito.ArgumentMatchers.eq(CallbackGuard.ALERT_TYPE_MISSING),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void blankWhitelistEntryIsTreatedAsNotConfigured() {
        RilapayProperties properties = new RilapayProperties();
        properties.getSecurity().setNotifyIpWhitelist(List.of(" "));
        CallbackGuard guard = new CallbackGuard(properties, mock(AlertService.class));
        assertThat(guard.effectiveWhitelist()).isEmpty();
        assertThatCode(() -> guard.verifySource("198.51.100.9", "WECHAT")).doesNotThrowAnyException();
    }

    private AlertService alertService() {
        return new AlertService(mock(AlertRecordRepository.class));
    }
}
