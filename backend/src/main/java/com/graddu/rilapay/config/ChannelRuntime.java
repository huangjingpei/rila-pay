package com.graddu.rilapay.config;

import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;

import java.util.List;

/**
 * 单个渠道的运行态：真实渠道是否就绪、缺失哪些配置、最终选中哪个适配器。
 */
public record ChannelRuntime(
        Channel channel,
        ChannelMode mode,
        boolean realReady,
        List<String> missingConfig,
        String message,
        PaymentChannelAdapter adapter
) {
}
