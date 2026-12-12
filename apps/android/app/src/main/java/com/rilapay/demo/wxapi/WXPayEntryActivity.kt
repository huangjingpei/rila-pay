package com.rilapay.demo.wxapi

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.rilapay.demo.AppConfig
import com.rilapay.demo.pay.PayReturnBus
import com.tencent.mm.opensdk.constants.ConstantsAPI
import com.tencent.mm.opensdk.modelbase.BaseReq
import com.tencent.mm.opensdk.modelbase.BaseResp
import com.tencent.mm.opensdk.openapi.IWXAPI
import com.tencent.mm.opensdk.openapi.IWXAPIEventHandler
import com.tencent.mm.opensdk.openapi.WXAPIFactory

/**
 * 微信支付回调页。
 * 约束：
 * 1) 包路径与类名必须是 {applicationId}.wxapi.WXPayEntryActivity（此处 applicationId = com.rilapay.demo）。
 * 2) 只把 errCode 作为「回到商户页」的信号，不作为支付结果；真正的结果通过 P2 查询确认。
 */
class WXPayEntryActivity : Activity(), IWXAPIEventHandler {

    private var api: IWXAPI? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = WXAPIFactory.createWXAPI(this, AppConfig.WECHAT_APP_ID)
        api?.handleIntent(intent, this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        api?.handleIntent(intent, this)
    }

    override fun onReq(req: BaseReq?) {
        // 本 Demo 不处理微信主动请求
    }

    override fun onResp(resp: BaseResp?) {
        if (resp != null && resp.type == ConstantsAPI.COMMAND_PAY_BY_WX) {
            PayReturnBus.publish(resp.errCode)
        }
        finish()
    }
}
