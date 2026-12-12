package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;

import java.util.List;

public record ChannelCapability(
        Channel channel,
        ChannelMode mode,
        boolean available,
        String reasonCode,
        String reasonMessage,
        List<SceneCapability> scenes
) {
}
