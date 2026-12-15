package com.rilapay.demo

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.alipay.sdk.app.EnvUtils
import com.alipay.sdk.app.PayTask
import com.rilapay.demo.pay.ApiException
import com.rilapay.demo.pay.ChannelCapability
import com.rilapay.demo.pay.ErrorCodes
import com.rilapay.demo.pay.Money
import com.rilapay.demo.pay.PayReturnBus
import com.rilapay.demo.pay.Payment
import com.rilapay.demo.pay.QueryResult
import com.rilapay.demo.pay.UnifiedPayClient
import com.tencent.mm.opensdk.modelpay.PayReq
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 商户页（下单 + 收银台 + 结果确认）。
 *
 * 设计要点：
 * - 只调用统一接口：P14 能力查询 / P1 下单 / P2 查询 / P3 关单；
 * - 微信与支付宝的差异只通过 channel 枚举与 channelParams 传递，无渠道专属业务路径；
 * - SDK 回执（微信 errCode / 支付宝 resultStatus）只作提示，结果以 P2 查询为准。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvOrderNo: TextView
    private lateinit var etAmount: EditText
    private lateinit var etSubject: EditText
    private lateinit var tvCapability: TextView
    private lateinit var btnCapability: Button
    private lateinit var btnWechat: Button
    private lateinit var btnAlipay: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvDetail: TextView
    private lateinit var btnRequery: Button
    private lateinit var btnClose: Button
    private lateinit var tvLog: TextView

    private val client = UnifiedPayClient()
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val logLines = ArrayDeque<String>()

    private var currentOutTradeNo: String? = null
    private var lastPayment: Payment? = null
    private var capabilityMap: Map<String, ChannelCapability> = emptyMap()
    private var polling = false
    private var pollCount = 0

    private val pollRunnable = Runnable { pollOnce() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // 支付宝 SDK 环境以服务端 capabilities 返回的 mode 为准（切生产无需改客户端）：
        // 能力查询回来后在 renderCapabilities 里 setEnv；此处先按兜底值初始化，
        // 避免用户在网络返回前点支付时环境未定。
        applyAlipayEnv(AppConfig.ALIPAY_SANDBOX_FALLBACK)
        bindViews()
        tvOrderNo.text = "下单时自动生成"
        btnCapability.setOnClickListener { loadCapabilities() }
        btnWechat.setOnClickListener { startPay(AppConfig.CHANNEL_WECHAT) }
        btnAlipay.setOnClickListener { startPay(AppConfig.CHANNEL_ALIPAY) }
        btnRequery.setOnClickListener { manualQuery() }
        btnClose.setOnClickListener { closeOrder() }

        appendLog("env=${AppConfig.ENV} baseUrl=${AppConfig.BASE_URL} signMode=${AppConfig.SIGN_MODE}")
        if (AppConfig.ENV == "stub") {
            appendLog("STUB 模式：prepayId/orderStr 为占位值，无法拉起真实收银台，属预期（docs/06 B1）")
        } else if (AppConfig.SIGN_MODE == "stub") {
            // 线上服务端 RILAPAY_API_SIGNATURE_ENABLED=false 时合法；
            // 一旦服务端开启验签，客户端必须切 signService，否则全部请求 401（docs/06 B3）
            appendLog("提示：服务端当前未开启请求验签，X-Signature=STUB 可用；开启验签后需切 signService")
        }
        loadCapabilities()
    }

    override fun onResume() {
        super.onResume()
        PayReturnBus.consume()?.let { result ->
            appendLog(PayReturnBus.describe(result.errCode))
            if (currentOutTradeNo != null) {
                showStatus("正在确认是否到账…", "#E37318")
                startPolling()
            }
        }
    }

    override fun onDestroy() {
        ui.removeCallbacks(pollRunnable)
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------------- 能力查询（P14） ----------------

    private fun loadCapabilities() {
        tvCapability.text = "加载中…"
        io.execute {
            try {
                val list = client.capabilities()
                ui.post { renderCapabilities(list) }
            } catch (e: Exception) {
                ui.post {
                    val msg = if (e is ApiException) e.display() else (e.message ?: "未知错误")
                    appendLog("P14 能力查询失败：$msg")
                    tvCapability.text = "能力查询失败：$msg\n（点击支付将直接调用 P1，由服务端裁决）"
                    capabilityMap = emptyMap()
                    refreshPayButtons()
                }
            }
        }
    }

    private fun renderCapabilities(list: List<ChannelCapability>) {
        capabilityMap = list.associateBy { it.channel }
        // 服务端是渠道模式的唯一真相源：支付宝 sandbox=true ⇄ mode=SANDBOX 必须一致。
        // 据此切 SDK 环境，切生产只改服务端开关即可，客户端不再需要重新发版。
        val aliMode = capabilityMap[AppConfig.CHANNEL_ALIPAY]?.mode
        if (!aliMode.isNullOrBlank()) {
            val sandbox = aliMode.equals("SANDBOX", ignoreCase = true)
            applyAlipayEnv(sandbox)
            appendLog("支付宝 SDK 环境已按服务端 mode=$aliMode 设为 ${if (sandbox) "SANDBOX(沙箱版)" else "ONLINE(正式版)"}")
        }
        val lines = mutableListOf<String>()
        for (c in list) {
            val appScene = c.scene(AppConfig.SCENE)
            val mark = if (appScene?.available == true) "可用" else "不可用"
            val reason = appScene?.reasonCode?.let { " ${it} ${appScene.reasonMessage ?: ""}" } ?: ""
            lines.add("${c.channel} · ${c.mode} · ${appScene?.productName ?: AppConfig.SCENE} → $mark$reason")
        }
        tvCapability.text = if (lines.isEmpty()) "未返回能力数据" else lines.joinToString("\n")
        appendLog("P14 能力：${lines.joinToString(" | ")}")
        refreshPayButtons()
    }

    /** 真正调用 EnvUtils.setEnv 的唯一出口，重复设置同一环境会被记住，避免无谓重置。 */
    private var alipayEnvSandbox: Boolean? = null

    /** 用户已确认装了沙箱版钱包；同一会话内只提示一次。 */
    private var alipaySandboxConfirmed = false

    private fun applyAlipayEnv(sandbox: Boolean) {
        if (alipayEnvSandbox == sandbox) return
        EnvUtils.setEnv(if (sandbox) EnvUtils.EnvEnum.SANDBOX else EnvUtils.EnvEnum.ONLINE)
        alipayEnvSandbox = sandbox
    }

    /** 能力不可用时置灰按钮，避免「点了没反应」的入口（01 §1.3 / 02 P14） */
    private fun refreshPayButtons() {
        if (capabilityMap.isEmpty()) {
            btnWechat.isEnabled = true
            btnAlipay.isEnabled = true
            return
        }
        btnWechat.isEnabled = capabilityMap[AppConfig.CHANNEL_WECHAT]?.scene(AppConfig.SCENE)?.available == true
        btnAlipay.isEnabled = capabilityMap[AppConfig.CHANNEL_ALIPAY]?.scene(AppConfig.SCENE)?.available == true
    }

    // ---------------- 下单（P1） ----------------

    private fun startPay(channel: String) {
        val amountFen = parseAmountFen() ?: return
        val subject = etSubject.text.toString().trim().ifBlank { "Rilapay 联调商品" }
        val outTradeNo = newOutTradeNo()

        currentOutTradeNo = outTradeNo
        lastPayment = null
        tvOrderNo.text = outTradeNo
        showStatus("下单中…", "#E37318")
        tvDetail.text = "channel=$channel scene=${AppConfig.SCENE} amount=${amountFen} 分"
        appendLog("P1 下单 outTradeNo=$outTradeNo channel=$channel amount=$amountFen")

        io.execute {
            try {
                val payment = client.createPayment(
                    outTradeNo = outTradeNo,
                    channel = channel,
                    scene = AppConfig.SCENE,
                    amountFen = amountFen,
                    subject = subject
                )
                ui.post { onPaymentCreated(payment) }
            } catch (e: Exception) {
                ui.post { onPayError(e) }
            }
        }
    }

    private fun onPaymentCreated(payment: Payment) {
        lastPayment = payment
        appendLog("P1 OK status=${payment.status} nextAction=${payment.nextAction}")
        appendLog("channelParams=${payment.channelParams}")
        tvDetail.text = detailText(payment, null)
        val openingHint = if (payment.channel == AppConfig.CHANNEL_WECHAT) "正在打开微信收银台…" else "正在打开支付宝收银台…"
        showStatus("已下单，$openingHint", "#E37318")

        when (payment.channel) {
            AppConfig.CHANNEL_WECHAT -> launchWechat(payment)
            AppConfig.CHANNEL_ALIPAY -> launchAlipay(payment)
            else -> showStatus("未知渠道", "#D83931")
        }
    }

    // ---------------- 微信 APP 支付 ----------------

    private fun launchWechat(payment: Payment) {
        val params = payment.channelParams
        val appId = params.optString("appId").ifBlank { AppConfig.WECHAT_APP_ID }
        val api = WXAPIFactory.createWXAPI(this, appId, true)
        api.registerApp(appId)

        if (!api.isWXAppInstalled) {
            appendLog("isWXAppInstalled=false：请确认已安装微信，且 manifest <queries> 已声明 com.tencent.mm")
            showStatus("未安装微信", "#D83931")
            startPolling()
            return
        }

        val req = PayReq()
        req.appId = appId
        req.partnerId = params.optString("partnerId")
        req.prepayId = params.optString("prepayId")
        req.packageValue = params.optString("package")
        req.nonceStr = params.optString("nonceStr")
        req.timeStamp = params.optString("timeStamp")
        req.sign = params.optString("sign")

        val missing = listOf("partnerId" to req.partnerId, "prepayId" to req.prepayId, "package" to req.packageValue,
            "nonceStr" to req.nonceStr, "timeStamp" to req.timeStamp, "sign" to req.sign)
            .filter { it.second.isBlank() }
            .map { it.first }
        if (missing.isNotEmpty()) {
            appendLog("微信下单参数缺失：$missing，无法拉起收银台")
            showStatus("微信支付参数缺失", "#D83931")
            startPolling()
            return
        }

        val sent = api.sendReq(req)
        appendLog("微信 sendReq=$sent")
        if (!sent) {
            showStatus("拉起微信失败", "#D83931")
            appendLog("排查：包名/应用签名与开放平台移动应用不一致、AppID 未绑定商户号、未开通 APP 支付")
        } else {
            showStatus("等待支付…", "#E37318")
        }
        startPolling()
    }

    // ---------------- 支付宝 APP 支付 ----------------

    private fun launchAlipay(payment: Payment) {
        val orderStr = payment.channelParams.optString("orderStr")
        if (orderStr.isBlank()) {
            appendLog("channelParams 缺少 orderStr，无法拉起支付宝")
            showStatus("缺少 orderStr", "#D83931")
            return
        }
        // 拉起前必须以服务端返回的 mode 为准；拿不到就拒绝拉起，绝不能沿用兜底值把真实单切到沙箱。
        val aliMode = capabilityMap[AppConfig.CHANNEL_ALIPAY]?.mode
        if (aliMode.isNullOrBlank()) {
            appendLog("未获取到 ALIPAY 渠道 mode，拒绝拉起支付（避免真实订单被切到沙箱环境）")
            showStatus("渠道模式未知", "#D83931")
            tvDetail.text = "尚未获取到服务端渠道能力（ALIPAY.mode），无法确定支付宝 SDK 环境。\n" +
                "请等待能力查询完成或点「能力查询」重试；当前订单 ${payment.outTradeNo} 仍为 PAYING，可「重新查询」。"
            return
        }
        val sandboxNow = aliMode.equals("SANDBOX", ignoreCase = true)
        applyAlipayEnv(sandboxNow)
        // 手机未安装支付宝客户端时无法拉起收银台，提前给出明确提示
        val installed = try {
            packageManager.getPackageInfo("com.eg.android.AlipayGphone", 0)
            true
        } catch (e: Exception) {
            false
        }
        if (!installed) {
            appendLog("未检测到支付宝客户端（com.eg.android.AlipayGphone），无法拉起收银台")
            showStatus("未安装支付宝 APP", "#D83931")
            tvDetail.text = "手机上还没有安装支付宝。\n请先安装支付宝客户端后再重新下单支付（沙箱环境需登录沙箱买家账号）。\n当前订单 ${payment.outTradeNo} 仍为 PAYING，可点「重新查询」确认。"
            return
        }
        // 沙箱单必须由「支付宝客户端沙箱版 + 沙箱买家账号」支付。
        // 用正式版支付宝付沙箱单，官方会报「你的访问已超时，请稍后再试」。
        // 拉起前强提示一次，避免用户被误导为服务端/网络故障。
        if (sandboxNow && !alipaySandboxConfirmed) {
            appendLog("沙箱支付前置提示：必须用沙箱版支付宝钱包 + 沙箱买家账号，正式版会报「访问已超时」")
            AlertDialog.Builder(this)
                .setTitle("沙箱支付环境确认")
                .setMessage(
                    "当前是【沙箱订单 0.10 元】，必须用「支付宝客户端沙箱版」+ 沙箱买家账号付款。\n\n" +
                    "如果手机上装的是正式版支付宝，会弹出「你的访问已超时，请稍后再试」——这是环境不匹配，不是网络问题。\n\n" +
                    "请确认：\n① 已安装沙箱版支付宝（图标带「沙箱版」字样）；\n② 已用沙箱买家账号登录。"
                )
                .setPositiveButton("已装沙箱版，继续支付") { _, _ ->
                    alipaySandboxConfirmed = true
                    launchAlipay(payment)
                }
                .setNeutralButton("我装的是正式版，说明") { _, _ ->
                    showStatus("需用沙箱版钱包", "#D83931")
                    tvDetail.text = "正式版支付宝无法支付沙箱订单（会报访问超时）。\n" +
                        "请到支付宝开放平台 → 沙箱环境 → 沙箱工具 → 支付宝客户端沙箱版，扫码下载安装；\n" +
                        "沙箱版包名不同，可与正式版共存（无需卸载）；用沙箱买家账号登录后重试。\n" +
                        "当前订单 ${payment.outTradeNo} 仍为 PAYING，可「重新查询」。"
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val activity = this
        io.execute {
            // PayTask.payV2 必须在非主线程调用
            val result: Map<String, String> = PayTask(activity).payV2(orderStr, true)
            val resultStatus = result["resultStatus"] ?: "-"
            val memo = result["memo"] ?: ""
            ui.post {
                val desc = when (resultStatus) {
                    "9000" -> "支付宝 SDK 提示：支付成功"
                    "8000", "6004" -> "支付宝 SDK 提示：处理中"
                    "4000" -> "支付宝 SDK 提示：支付失败"
                    "6001" -> "支付宝 SDK 提示：用户取消"
                    "6002" -> "支付宝 SDK 提示：网络异常"
                    else -> "支付宝 SDK 返回 resultStatus=$resultStatus"
                }
                appendLog("$desc memo=$memo（仅提示，以 P2 查询为准）")
                when (resultStatus) {
                    "6001" -> {
                        showStatus("已取消支付", "#8F959E")
                        tvDetail.text = "outTradeNo: ${currentOutTradeNo}\n支付宝收银台已取消，可重新点蓝色按钮下单"
                    }
                    "4000", "6002" -> {
                        showStatus(desc, "#D83931")
                        tvDetail.text = "outTradeNo: ${currentOutTradeNo}\nSDK resultStatus=$resultStatus memo=$memo"
                    }
                    else -> {
                        showStatus("已返回，正在确认是否到账…", "#E37318")
                        startPolling()
                    }
                }
            }
        }
    }

    // ---------------- 结果确认（P2 轮询） ----------------

    private fun startPolling() {
        if (currentOutTradeNo == null) return
        polling = true
        pollCount = 0
        ui.removeCallbacks(pollRunnable)
        ui.postDelayed(pollRunnable, 600)
    }

    private fun manualQuery() {
        ui.removeCallbacks(pollRunnable)
        polling = false
        io.execute {
            try {
                val no = currentOutTradeNo
                if (no == null) {
                    ui.post { appendLog("尚无订单，请先下单") }
                    return@execute
                }
                val result = client.queryPayment(no, true)
                ui.post { renderQuery(result, manual = true) }
            } catch (e: Exception) {
                ui.post { onQueryError(e) }
            }
        }
    }

    private fun pollOnce() {
        val no = currentOutTradeNo ?: return
        io.execute {
            try {
                val result = client.queryPayment(no, false)
                ui.post { renderQuery(result, manual = false) }
            } catch (e: Exception) {
                ui.post { onQueryError(e) }
            }
        }
    }

    private fun renderQuery(result: QueryResult, manual: Boolean) {
        val payment = result.payment
        lastPayment = payment
        tvDetail.text = detailText(payment, result)
        appendLog("P2 ${payment.outTradeNo} status=${payment.status} paidAmount=${payment.paidAmount} stale=${result.stale}")

        when (payment.status) {
            "PAID" -> {
                polling = false
                showStatus("✅ 支付成功", "#2EA121")
                appendLog("支付成功：以 P2 查询结果为准，paidAmount=${payment.paidAmount} 分，channelTradeNo=${payment.channelTradeNo ?: "-"}")
            }
            "CLOSED" -> {
                polling = false
                showStatus("订单已关闭", "#8F959E")
            }
            "REFUNDED" -> {
                polling = false
                showStatus("退款状态：${payment.status}", "#3370FF")
            }
            "REFUNDING" -> showStatus("退款中", "#3370FF")
            else -> {
                showStatus("支付中…", "#E37318")
                if (manual) {
                    polling = false
                } else {
                    scheduleNextPoll()
                }
            }
        }
        refreshPayButtons()
    }

    private fun scheduleNextPoll() {
        if (!polling) return
        if (pollCount >= AppConfig.POLL_MAX_TIMES) {
            polling = false
            appendLog("轮询结束（${AppConfig.POLL_MAX_TIMES} 次），可点击「重新查询」继续确认")
            return
        }
        pollCount += 1
        ui.postDelayed(pollRunnable, AppConfig.POLL_INTERVAL_MS)
    }

    private fun onQueryError(e: Exception) {
        val message = if (e is ApiException) e.display() else (e.message ?: "查询失败")
        appendLog("P2 查询失败：$message")
        val retryable = e is ApiException && e.retryable
        if (retryable && polling) {
            scheduleNextPoll()
        } else {
            polling = false
            showStatus("查询失败", "#D83931")
        }
    }

    private fun onPayError(e: Exception) {
        refreshPayButtons()
        if (e is ApiException) {
            appendLog("P1 失败：${e.display()} requestId=${e.requestId}")
            showStatus(ErrorCodes.text(e.code), "#D83931")
            tvDetail.text = "${e.message}\ncode=${e.code}\nrequestId=${e.requestId}"
            if (e.code == "30003") {
                appendLog("30003 结果未知：不要重复下单，先点「重新查询」以查询结果为准")
            }
        } else {
            appendLog("P1 失败：${e.message}")
            showStatus("网络/系统异常", "#D83931")
            tvDetail.text = e.message ?: "未知异常"
        }
    }

    // ---------------- 关单（P3） ----------------

    private fun closeOrder() {
        val no = currentOutTradeNo
        if (no == null) {
            appendLog("尚无订单，无法关单")
            return
        }
        io.execute {
            try {
                val payment = client.closePayment(no, "USER_CANCEL")
                ui.post {
                    polling = false
                    ui.removeCallbacks(pollRunnable)
                    lastPayment = payment
                    showStatus("订单已关闭", "#8F959E")
                    tvDetail.text = detailText(payment, null)
                    appendLog("P3 关单成功：已调用渠道关单，本地状态=${payment.status}")
                }
            } catch (e: Exception) {
                ui.post {
                    val message = if (e is ApiException) e.display() else (e.message ?: "关单失败")
                    appendLog("P3 关单失败：$message")
                    showStatus("关单失败", "#D83931")
                }
            }
        }
    }

    // ---------------- 工具方法 ----------------

    private fun bindViews() {
        tvOrderNo = findViewById(R.id.tvOrderNo)
        etAmount = findViewById(R.id.etAmount)
        etSubject = findViewById(R.id.etSubject)
        tvCapability = findViewById(R.id.tvCapability)
        btnCapability = findViewById(R.id.btnCapability)
        btnWechat = findViewById(R.id.btnWechat)
        btnAlipay = findViewById(R.id.btnAlipay)
        tvStatus = findViewById(R.id.tvStatus)
        tvDetail = findViewById(R.id.tvDetail)
        btnRequery = findViewById(R.id.btnRequery)
        btnClose = findViewById(R.id.btnClose)
        tvLog = findViewById(R.id.tvLog)
    }

    private fun parseAmountFen(): Long? {
        val text = etAmount.text.toString().trim()
        if (text.isEmpty()) {
            showStatus("请输入金额", "#D83931")
            return null
        }
        return try {
            val yuan = BigDecimal(text)
            if (yuan.scale() > 2) {
                showStatus("金额最多两位小数", "#D83931")
                return null
            }
            val fen = yuan.multiply(BigDecimal(100)).setScale(0, RoundingMode.UNNECESSARY).toLong()
            if (fen < 1) {
                showStatus("金额必须大于 0", "#D83931")
                return null
            }
            fen
        } catch (e: Exception) {
            showStatus("金额格式非法", "#D83931")
            appendLog("金额解析失败：$text")
            null
        }
    }

    private fun newOutTradeNo(): String {
        val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.CHINA).format(Date())
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val rand = (1..4).map { chars[(Math.random() * chars.length).toInt()] }.joinToString("")
        return "R$ts$rand"
    }

    private fun detailText(payment: Payment, query: QueryResult?): String {
        val sb = StringBuilder()
        sb.append("outTradeNo: ${payment.outTradeNo}\n")
        sb.append("channel/scene: ${payment.channel} / ${payment.scene}\n")
        sb.append("status: ${payment.status}  nextAction: ${payment.nextAction}\n")
        sb.append("amount: ${Money.fenToYuan(payment.amount)} 元（${payment.amount} 分）\n")
        sb.append("paidAmount: ${Money.fenToYuan(payment.paidAmount)} 元\n")
        if (!payment.channelTradeNo.isNullOrBlank()) sb.append("channelTradeNo: ${payment.channelTradeNo}\n")
        if (!payment.paidAt.isNullOrBlank()) sb.append("paidAt: ${payment.paidAt}\n")
        if (!payment.expireAt.isNullOrBlank()) sb.append("expireAt: ${payment.expireAt}\n")
        query?.let {
            sb.append("queriedAt: ${it.queriedAt ?: "-"}  stale: ${it.stale}\n")
        }
        return sb.toString().trimEnd()
    }

    private fun showStatus(title: String, colorHex: String) {
        tvStatus.text = title
        tvStatus.setTextColor(Color.parseColor(colorHex))
    }

    private fun appendLog(line: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        logLines.addLast("[$time] $line")
        while (logLines.size > 200) logLines.removeFirst()
        tvLog.text = logLines.joinToString("\n")
    }
}
