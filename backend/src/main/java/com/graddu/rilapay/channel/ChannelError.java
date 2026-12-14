package com.graddu.rilapay.channel;

import com.graddu.rilapay.common.ApiCode;

public record ChannelError(ApiCode code, String rawCode, String rawMessage, boolean circuitRelevant) {

    /** 普通渠道错误：业务失败和真实的渠道故障都计入熔断可用性判断。 */
    public static ChannelError of(ApiCode code, String rawCode, String rawMessage) {
        return new ChannelError(code, rawCode, rawMessage, true);
    }

    /**
     * 网关级瞬时错误（504/502/503、网关 HTML 错误页、连接重置）：
     * 这类是基础设施抖动，不代表渠道不可用，不能计入熔断——
     * 否则沙箱网关抖一下就触发 50002，把正常的下单/查单全挡在门外。
     */
    public static ChannelError transientOf(ApiCode code, String rawCode, String rawMessage) {
        return new ChannelError(code, rawCode, rawMessage, false);
    }
}
