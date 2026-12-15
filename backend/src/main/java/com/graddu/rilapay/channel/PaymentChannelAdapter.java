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
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.Scene;

import java.util.Map;
import java.util.Optional;

/**
 * 渠道适配层 SPI（对应 01 §2.5.8）。方法签名只出现统一模型，不暴露任何渠道 DTO。
 * 新增渠道 = 新增一个实现 + 注册，网关/业务/前端不改。
 */
public interface PaymentChannelAdapter {

    Channel channel();

    ChannelMode mode();

    ChannelCapability capability();

    PrepayResult prepay(PrepayCommand command);

    QueryResult query(QueryCommand command);

    CloseResult close(QueryCommand command);

    RefundResult refund(RefundCommand command);

    RefundQueryResult queryRefund(RefundQueryCommand command);

    /** 验签 + 解密 + 标准化；验签失败必须抛 ChannelException(30002)，不得先处理后验签。 */
    NotifyResult parseNotify(Map<String, String> headers, String body, String contentType);

    BillResult downloadBill(BillCommand command);

    /** 该场景在渠道侧配置的默认 AppID（缺省则由调用方传入）。 */
    default Optional<String> defaultAppId(Scene scene) {
        return Optional.empty();
    }

    /** 回调处理成功时应答体：平台约定格式由渠道适配器自己给出，控制器不再按渠道写分支。 */
    String notifySuccessBody();

    /** 回调处理失败时应答体（平台非 2xx 才会重试，应答体同样按渠道约定）。 */
    String notifyFailBody(String message);
}
