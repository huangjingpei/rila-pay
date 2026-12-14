#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
支付宝「支付成功 → PAID」回调链路回归验证。

原理：本地实例的支付宝验签公钥临时指向「应用公钥」，再用「应用私钥」按支付宝
RSA2 规则自签一条 TRADE_SUCCESS 通知，从而在不依赖沙箱钱包的情况下，完整、真实地
走一遍线上同款链路：HTTP 入口 → CallbackGuard → AlipaySignature.rsaCheckV1 验签 →
parseNotify → NotifyService 幂等领取 → PaymentService 金额校验 + CAS 置 PAID → 事件投递。

【安全边界】此脚本只应对本地隔离实例（默认 127.0.0.1:8099 + 独立 H2 库）运行。
线上实例的验签公钥是真正的支付宝公钥，无法用应用私钥伪造，本脚本对线上无效。
配套 verify-paid-chain.sh 会自动起停隔离实例，勿手工指向生产地址。

用法：python3 verify-paid-chain.py [base_url] [token]
"""
import base64
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = sys.argv[1] if len(sys.argv) > 1 else os.environ.get("PAY_BASE", "http://127.0.0.1:8099")
TOKEN = sys.argv[2] if len(sys.argv) > 2 else os.environ.get("PAY_TOKEN", "cbtest")
HERE = os.path.dirname(os.path.abspath(__file__))
CERTS = os.path.normpath(os.path.join(HERE, "..", "config", "certs"))
KEY = os.path.join(CERTS, "alipay_app_private_key.pem")
APP_ID = os.environ.get("ALIPAY_APP_ID", "9021000163685784")


def http(method, path, data=None, form=False, headers=None):
    h = dict(headers or {})
    url = BASE + path
    if data is None:
        req = urllib.request.Request(url, method=method, headers=h)
    elif form:
        body = urllib.parse.urlencode(data).encode()
        req = urllib.request.Request(url, data=body, method=method, headers=h)
    else:
        body = json.dumps(data).encode()
        h["Content-Type"] = "application/json"
        req = urllib.request.Request(url, data=body, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def sign(params):
    """支付宝 RSA2 签名：排除 sign/sign_type，按 key 字典序拼 k=v&...，SHA256withRSA。"""
    content = "&".join(f"{k}={params[k]}" for k in sorted(params)
                       if k not in ("sign", "sign_type"))
    out = subprocess.run(
        ["openssl", "dgst", "-sha256", "-sign", KEY],
        input=content.encode(), capture_output=True, check=True).stdout
    return base64.b64encode(out).decode()


def create_order():
    st, b = http("POST", "/api/console/orders",
                 {"channel": "ALIPAY", "scene": "APP", "amount": 10,
                  "subject": "回调链路验证"},
                 headers={"X-Console-Token": TOKEN})
    assert st == 200, (st, b)
    d = json.loads(b)
    assert d.get("success"), d
    return d["data"]["order"]


def order_detail(no):
    st, b = http("GET", f"/api/console/orders/{urllib.parse.quote(no)}",
                 headers={"X-Console-Token": TOKEN})
    assert st == 200, (st, b)
    return json.loads(b)["data"]


def build_notify(no, trade_no, notify_time="2026-12-15 03:20:00",
                 status="TRADE_SUCCESS", total="0.10"):
    p = {
        "app_id": APP_ID,
        "charset": "utf-8",
        "notify_time": notify_time,
        "out_trade_no": no,
        "seller_id": "2088721101502920",
        "sign_type": "RSA2",
        "trade_no": trade_no,
        "trade_status": status,
        "total_amount": total,
    }
    p["sign"] = sign(p)
    return p


def main():
    if not os.path.exists(KEY):
        print(f"[FAIL] 缺应用私钥: {KEY}")
        sys.exit(2)
    print(f"[INFO] 目标实例 {BASE}  令牌 {TOKEN[:4]}***")

    print("=== 1. 创建支付宝沙箱 APP 订单 ===")
    order = create_order()
    no = order["outTradeNo"]
    print(f"  订单号={no} 状态={order['status']} 金额={order['amount']}分 模式={order['channelMode']}")
    assert order["channelMode"] == "SANDBOX", order

    print("=== 2. 发送 TRADE_SUCCESS 回调（应用私钥自签，模拟支付宝网关）===")
    payload = build_notify(no, "2026121522001400000000000001")
    st, b = http("POST", "/v1/notify/alipay", payload, form=True)
    print(f"  HTTP {st} 响应={b!r}")
    assert st == 200 and b == "success", (st, b)

    time.sleep(0.5)
    print("=== 3. 断言订单变为 PAID ===")
    d = order_detail(no)
    o = d["order"]
    print(f"  状态={o['status']} 实收={o['paidAmount']}分 渠道交易号={o['channelTradeNo']}")
    assert o["status"] == "PAID", o
    assert o["paidAmount"] == 10, o
    assert o["channelTradeNo"] == "2026121522001400000000000001", o
    print(f"  事件数={len(d['events'])} 回调记录数={len(d['notifies'])}")
    assert len(d["events"]) > 0, "未产生支付成功事件"
    assert len(d["notifies"]) > 0, "未记录回调"
    notify = d["notifies"][0]
    print(f"  回调验签={notify.get('verifyResult')} 处理状态={notify.get('processStatus')}")
    assert notify.get("verifyResult") == "PASS", notify
    assert notify.get("processStatus") == "PROCESSED", notify

    print("=== 4. 幂等重投同一回调（应仍 success，事件不重复）===")
    st, b = http("POST", "/v1/notify/alipay", payload, form=True)
    time.sleep(0.3)
    d2 = order_detail(no)
    print(f"  HTTP {st} 响应={b!r} 订单状态={d2['order']['status']} 事件数={len(d2['events'])}")
    assert st == 200 and b == "success", (st, b)
    assert len(d2["events"]) == len(d["events"]), "幂等失效：事件重复产生"

    print("=== 5. 金额篡改回调（不同 notify_time 避开幂等，应被金额校验拒绝）===")
    bad = build_notify(no, "2026121522001400000000000002",
                       notify_time="2026-12-15 03:25:00", total="1.00")
    st, b = http("POST", "/v1/notify/alipay", bad, form=True)
    print(f"  HTTP {st} 响应={b!r}")
    assert st >= 400, (st, b)

    print("=== 6. 伪造签名回调（应被验签拒绝）===")
    fake = build_notify(no, "2026121522001400000000000003",
                        notify_time="2026-12-15 03:26:00")
    fake["sign"] = "AAAA" + fake["sign"][4:]
    st, b = http("POST", "/v1/notify/alipay", fake, form=True)
    print(f"  HTTP {st} 响应={b!r}")
    assert st >= 400, (st, b)

    print("\n✅ 全链路验证通过：验签 → 幂等 → 金额校验 → CAS置PAID → 事件投递 → 拒绝篡改/伪造")


if __name__ == "__main__":
    main()
