#!/usr/bin/env node
/**
 * Stub 网关冒烟测试：验证三端 Demo 依赖的统一接口契约行为。
 * 用法：先启动 node backend/mock-gateway/server.js，再运行 node backend/mock-gateway/smoke-test.mjs
 * 覆盖：P14 能力 / P1 下单与幂等 / P2 查询 / P3 关单 / 统一错误码 / 场景禁用
 */

const BASE = process.env.SMOKE_BASE || 'http://127.0.0.1:8787';

let seq = 0;
function headers(extra = {}) {
  seq += 1;
  return {
    'Content-Type': 'application/json',
    'X-Request-Id': 'smoke-' + Date.now() + '-' + seq,
    'X-Timestamp': String(Math.floor(Date.now() / 1000)),
    'X-Nonce': 'smoke' + Date.now() + seq,
    'X-Signature': 'STUB',
    'Idempotency-Key': 'smoke-' + Date.now() + '-' + seq,
    ...extra,
  };
}

async function call(method, path, body) {
  const res = await fetch(BASE + path, {
    method,
    headers: headers(),
    body: method === 'GET' ? undefined : JSON.stringify(body || {}),
  });
  return { status: res.status, body: await res.json() };
}

let passed = 0;
let failed = 0;
function assert(name, condition, detail) {
  if (condition) {
    passed += 1;
    console.log('PASS  ' + name);
  } else {
    failed += 1;
    console.log('FAIL  ' + name + (detail ? ' :: ' + JSON.stringify(detail) : ''));
  }
}

function newNo(prefix) {
  return prefix + Date.now().toString().slice(-10) + Math.floor(Math.random() * 9);
}

async function main() {
  // 1. 能力查询
  const caps = await call('GET', '/v1/capabilities?channel=WECHAT&scene=MINI_PROGRAM');
  const capsBody = caps.body;
  assert('P14 返回统一包络', capsBody.success === true && capsBody.code === '0', capsBody);
  const wxScene = capsBody.data.channels[0].scenes[0];
  assert('P14 返回 MINI_PROGRAM 场景与必填字段', wxScene.scene === 'MINI_PROGRAM' && wxScene.requiredFields.includes('openId'), wxScene);

  // 2. 微信小程序下单
  const no = newNo('R');
  const created = await call('POST', '/v1/payments', {
    outTradeNo: no,
    channel: 'WECHAT',
    scene: 'MINI_PROGRAM',
    amount: 1,
    currency: 'CNY',
    subject: 'Smoke 微信小程序',
    openId: 'oSMOKE_OPENID',
    appId: 'wxPLACEHOLDER0000000',
  });
  const payment = created.body.data && created.body.data.payment;
  assert('P1 微信小程序下单成功且 status=PAYING', created.body.code === '0' && payment.status === 'PAYING', created.body);
  assert('P1 返回 SDK nextAction', payment.nextAction === 'SDK', payment);
  const params = payment.channelParams;
  assert(
    'P1 channelParams 符合契约（appId/timeStamp/nonceStr/package/paySign）',
    ['appId', 'timeStamp', 'nonceStr', 'package', 'paySign'].every((k) => typeof params[k] === 'string' && params[k].length > 0),
    params
  );

  // 3. 幂等：同 outTradeNo 返回首次结果
  const again = await call('POST', '/v1/payments', {
    outTradeNo: no,
    channel: 'WECHAT',
    scene: 'MINI_PROGRAM',
    amount: 1,
    currency: 'CNY',
    subject: 'Smoke 微信小程序',
    openId: 'oSMOKE_OPENID',
  });
  assert(
    'P1 幂等：同单号返回同一 paySign',
    again.body.code === '0' && again.body.data.payment.channelParams.paySign === params.paySign,
    again.body
  );

  // 4. 查询（未支付）
  const q1 = await call('GET', '/v1/payments/' + no);
  assert('P2 未支付时 status=PAYING 且 stale=false', q1.body.code === '0' && q1.body.data.payment.status === 'PAYING' && q1.body.data.stale === false, q1.body);

  // 5. 模拟平台回调（Stub 专用 dev 接口）
  const settle = await fetch(BASE + '/v1/dev/payments/' + no + '/settle', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ status: 'PAID' }),
  });
  const settleBody = await settle.json();
  assert('DEV 模拟支付成功', settleBody.success === true, settleBody);

  // 6. 查询（已支付）
  const q2 = await call('GET', '/v1/payments/' + no + '?refresh=true');
  const paid = q2.body.data.payment;
  assert('P2 支付后 status=PAID 且 paidAmount=amount', paid.status === 'PAID' && paid.paidAmount === paid.amount, paid);
  assert('P2 支付后返回 channelTradeNo 与 paidAt', !!paid.channelTradeNo && !!paid.paidAt, paid);
  assert('P2 支付后 nextAction=NONE', paid.nextAction === 'NONE', paid);

  // 7. 支付宝小程序下单（渠道无关的同一接口）
  const aliNo = newNo('A');
  const ali = await call('POST', '/v1/payments', {
    outTradeNo: aliNo,
    channel: 'ALIPAY',
    scene: 'MINI_PROGRAM',
    amount: 100,
    currency: 'CNY',
    subject: 'Smoke 支付宝小程序',
  });
  assert(
    'P1 支付宝小程序返回 tradeNo（同一接口，仅枚举不同）',
    ali.body.code === '0' && typeof ali.body.data.payment.channelParams.tradeNo === 'string',
    ali.body
  );

  // 8. 关单
  const close = await call('POST', '/v1/payments/' + aliNo + '/close', { reason: 'USER_CANCEL' });
  assert('P3 关单成功且 status=CLOSED', close.body.code === '0' && close.body.data.payment.status === 'CLOSED' && close.body.data.closed === true, close.body);

  // 9. 统一错误码
  const badAmount = await call('POST', '/v1/payments', {
    outTradeNo: newNo('B'),
    channel: 'WECHAT',
    scene: 'MINI_PROGRAM',
    amount: 0,
    currency: 'CNY',
    subject: 'bad amount',
    openId: 'oX',
  });
  assert('金额为 0 → 10002', badAmount.body.code === '10002', badAmount.body);

  const missingOpenId = await call('POST', '/v1/payments', {
    outTradeNo: newNo('C'),
    channel: 'WECHAT',
    scene: 'MINI_PROGRAM',
    amount: 1,
    currency: 'CNY',
    subject: 'missing openid',
  });
  assert('缺 openId → 30005', missingOpenId.body.code === '30005', missingOpenId.body);

  const badNo = await call('POST', '/v1/payments', {
    outTradeNo: '中文订单号',
    channel: 'WECHAT',
    scene: 'MINI_PROGRAM',
    amount: 1,
    currency: 'CNY',
    subject: 'bad no',
    openId: 'oX',
  });
  assert('非法订单号 → 10003', badNo.body.code === '10003', badNo.body);

  const notExist = await call('GET', '/v1/payments/R000000000000');
  assert('订单不存在 → 20001', notExist.body.code === '20001', notExist.body);

  // 10. 渠道超时模拟（30003）
  const timeoutRes = await fetch(BASE + '/v1/payments', {
    method: 'POST',
    headers: headers({ 'X-Dev-Simulate': '30003' }),
    body: JSON.stringify({
      outTradeNo: newNo('D'),
      channel: 'WECHAT',
      scene: 'MINI_PROGRAM',
      amount: 1,
      currency: 'CNY',
      subject: 'timeout',
      openId: 'oX',
    }),
  });
  const timeoutBody = await timeoutRes.json();
  assert('模拟渠道超时 → 30003', timeoutBody.code === '30003', timeoutBody);

  // 11. 场景未开通（30004）
  const disabledRes = await fetch(BASE + '/v1/payments', {
    method: 'POST',
    headers: headers({ 'X-Dev-Simulate': '30004' }),
    body: JSON.stringify({
      outTradeNo: newNo('E'),
      channel: 'ALIPAY',
      scene: 'APP',
      amount: 1,
      currency: 'CNY',
      subject: 'disabled',
    }),
  });
  const disabledBody = await disabledRes.json();
  assert('模拟产品未开通 → 30004', disabledBody.code === '30004', disabledBody);

  console.log('\n结果：PASS=' + passed + ' FAIL=' + failed);
  process.exit(failed === 0 ? 0 : 1);
}

main().catch((e) => {
  console.error('SMOKE ERROR', e);
  process.exit(1);
});
