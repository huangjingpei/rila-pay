package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.channel.model.ChannelCapability;
import com.graddu.rilapay.channel.model.SceneCapability;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.Scene;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道能力查询（P14）：前端必须以本接口结果为准渲染按钮，避免死按钮。
 */
@Service
public class CapabilityService {

    private final ChannelRegistry channelRegistry;

    public CapabilityService(ChannelRegistry channelRegistry) {
        this.channelRegistry = channelRegistry;
    }

    public Dtos.CapabilityData query(Channel channelFilter, Scene sceneFilter) {
        List<Dtos.ChannelCapData> channels = channelRegistry.capabilities().stream()
                .filter(cap -> channelFilter == null || cap.channel() == channelFilter)
                .map(cap -> toView(cap, sceneFilter))
                .toList();
        return new Dtos.CapabilityData(channels, Times.iso(Instant.now()));
    }

    private Dtos.ChannelCapData toView(ChannelCapability cap, Scene sceneFilter) {
        List<Dtos.SceneCapData> scenes = cap.scenes().stream()
                .filter(scene -> sceneFilter == null || scene.scene() == sceneFilter)
                .map(this::toView)
                .toList();
        String reasonCode = cap.reasonCode();
        String reasonMessage = cap.reasonMessage();
        if (cap.mode() == com.graddu.rilapay.domain.enums.ChannelMode.MOCK) {
            reasonMessage = reasonMessage == null ? "MOCK 渠道（不产生真实资金）" : reasonMessage;
        } else if (cap.mode() == com.graddu.rilapay.domain.enums.ChannelMode.SANDBOX) {
            reasonMessage = reasonMessage == null
                    ? "官方沙箱渠道（资金虚拟，不进入对公账户）" : reasonMessage;
        }
        return new Dtos.ChannelCapData(cap.channel(), cap.available(), cap.mode().name(),
                reasonCode, reasonMessage, scenes);
    }

    private Dtos.SceneCapData toView(SceneCapability scene) {
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("minAmount", scene.minAmount());
        limits.put("maxAmount", scene.maxAmount());
        return new Dtos.SceneCapData(scene.scene(), scene.available(), scene.productName(), limits,
                scene.requiredFields(), scene.supportsPartialRefund(), scene.reasonCode(), scene.reasonMessage());
    }
}
