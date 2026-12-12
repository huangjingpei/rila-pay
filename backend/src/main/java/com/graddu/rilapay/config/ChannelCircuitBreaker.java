package com.graddu.rilapay.config;

import com.graddu.rilapay.channel.ChannelError;
import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.domain.enums.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;

/**
 * 渠道熔断：连续失败达到阈值后在 {@code open-seconds} 内直接返回 50002，不再打渠道。
 * 目的是「渠道故障时保护自己」——避免请求堆积把超时拖成全站不可用（01 §2.5.7 / 03 §4.2 P1-5）。
 * 单实例内存状态；多实例时每个实例独立熔断，概率上仍能拦住大部分流量。
 */
@Slf4j
@Component
public class ChannelCircuitBreaker {

    private static final class State {
        private int consecutiveFailures;
        private long openUntilMillis;
    }

    private final RilapayProperties.Circuit config;
    private final Map<Channel, State> states = new EnumMap<>(Channel.class);
    private final Object lock = new Object();

    public ChannelCircuitBreaker(RilapayProperties properties) {
        this.config = properties.getCircuit();
        for (Channel channel : Channel.values()) {
            states.put(channel, new State());
        }
    }

    /** 熔断打开期间直接抛 50002（可重试），调用方无需感知。 */
    public void beforeCall(Channel channel) {
        if (!config.isEnabled()) {
            return;
        }
        synchronized (lock) {
            State state = states.get(channel);
            if (state != null && state.openUntilMillis > System.currentTimeMillis()) {
                throw new ChannelException(ChannelError.of(ApiCode.DEPENDENCY_UNAVAILABLE, "CIRCUIT_OPEN",
                        "渠道 " + channel + " 处于熔断期，请稍后重试"));
            }
        }
    }

    public void recordSuccess(Channel channel) {
        if (!config.isEnabled()) {
            return;
        }
        synchronized (lock) {
            State state = states.get(channel);
            if (state != null) {
                state.consecutiveFailures = 0;
            }
        }
    }

    /** 只有「渠道不可用类」错误才计入熔断；业务错误（订单不存在、已支付等）不影响可用性判断。 */
    public void recordFailure(Channel channel) {
        if (!config.isEnabled()) {
            return;
        }
        synchronized (lock) {
            State state = states.get(channel);
            if (state == null) {
                return;
            }
            state.consecutiveFailures++;
            if (state.consecutiveFailures >= Math.max(1, config.getFailureThreshold())) {
                state.consecutiveFailures = 0;
                state.openUntilMillis = System.currentTimeMillis() + Math.max(1, config.getOpenSeconds()) * 1000L;
                Metrics.inc(Metrics.CHANNEL_CIRCUIT_OPEN);
                log.error("渠道 {} 连续失败达到阈值，熔断 {} 秒", channel, config.getOpenSeconds());
            }
        }
    }

    public boolean isOpen(Channel channel) {
        synchronized (lock) {
            State state = states.get(channel);
            return state != null && state.openUntilMillis > System.currentTimeMillis();
        }
    }
}
