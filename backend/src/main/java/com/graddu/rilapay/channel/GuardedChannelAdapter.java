package com.graddu.rilapay.channel;

import com.graddu.rilapay.channel.model.BillCommand;
import com.graddu.rilapay.channel.model.BillResult;
import com.graddu.rilapay.channel.model.ChannelCapability;
import com.graddu.rilapay.channel.model.CloseResult;
import com.graddu.rilapay.channel.model.NotifyResult;
import com.graddu.rilapay.channel.model.PrepayCommand;
import com.graddu.rilapay.channel.model.PrepayResult;
import com.graddu.rilapay.channel.model.QueryCommand;
import com.graddu.rilapay.channel.model.QueryResult;
import com.graddu.rilapay.channel.model.RefundCommand;
import com.graddu.rilapay.channel.model.RefundQueryCommand;
import com.graddu.rilapay.channel.model.RefundQueryResult;
import com.graddu.rilapay.channel.model.RefundResult;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.config.ChannelCircuitBreaker;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.Scene;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 渠道适配器装饰器：在真实调用外包一层熔断，SPI 实现本身不需要关心熔断。
 * 入站回调（{@code parseNotify}）不参与熔断——渠道推过来的回调必须照常处理。
 */
public class GuardedChannelAdapter implements PaymentChannelAdapter {

    private final PaymentChannelAdapter delegate;
    private final ChannelCircuitBreaker breaker;

    public GuardedChannelAdapter(PaymentChannelAdapter delegate, ChannelCircuitBreaker breaker) {
        this.delegate = delegate;
        this.breaker = breaker;
    }

    public PaymentChannelAdapter delegate() {
        return delegate;
    }

    private <T> T call(Supplier<T> action) {
        breaker.beforeCall(delegate.channel());
        try {
            T result = action.get();
            breaker.recordSuccess(delegate.channel());
            return result;
        } catch (ChannelException e) {
            // 网关级瞬时错误标记为 circuitRelevant=false，不计入熔断：沙箱/生产网关偶发 504
            // 不代表渠道不可用，误计数会踢开熔断并向所有请求返回 50002。
            if (e.error().circuitRelevant()
                    && (e.error().code() == ApiCode.CHANNEL_TIMEOUT
                        || e.error().code() == ApiCode.CHANNEL_FAILED
                        || e.error().code() == ApiCode.DEPENDENCY_UNAVAILABLE)) {
                breaker.recordFailure(delegate.channel());
            }
            throw e;
        } catch (RuntimeException e) {
            breaker.recordFailure(delegate.channel());
            throw e;
        }
    }

    @Override
    public Channel channel() {
        return delegate.channel();
    }

    @Override
    public ChannelMode mode() {
        return delegate.mode();
    }

    @Override
    public ChannelCapability capability() {
        return delegate.capability();
    }

    @Override
    public PrepayResult prepay(PrepayCommand command) {
        return call(() -> delegate.prepay(command));
    }

    @Override
    public QueryResult query(QueryCommand command) {
        return call(() -> delegate.query(command));
    }

    @Override
    public CloseResult close(QueryCommand command) {
        return call(() -> delegate.close(command));
    }

    @Override
    public RefundResult refund(RefundCommand command) {
        return call(() -> delegate.refund(command));
    }

    @Override
    public RefundQueryResult queryRefund(RefundQueryCommand command) {
        return call(() -> delegate.queryRefund(command));
    }

    @Override
    public NotifyResult parseNotify(Map<String, String> headers, String body, String contentType) {
        return delegate.parseNotify(headers, body, contentType);
    }

    @Override
    public BillResult downloadBill(BillCommand command) {
        return call(() -> delegate.downloadBill(command));
    }

    @Override
    public Optional<String> defaultAppId(Scene scene) {
        return delegate.defaultAppId(scene);
    }

    @Override
    public String notifySuccessBody() {
        return delegate.notifySuccessBody();
    }

    @Override
    public String notifyFailBody(String message) {
        return delegate.notifyFailBody(message);
    }
}
