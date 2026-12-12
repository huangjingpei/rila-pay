const config = require('../../config/index');
const api = require('../../services/api-client');
const { yuanToFen, newOutTradeNo } = require('../../utils/format');

const RESULT_CODE_TEXT = {
  9000: '支付成功（客户端回执，待服务端确认）',
  8000: '支付处理中，请稍后查询',
  4000: '支付失败',
  5000: '重复请求或结果未知',
  6001: '用户取消支付',
  6002: '网络异常',
};

Page({
  data: {
    env: config.env,
    baseUrl: config.baseUrl,
    channel: config.channel,
    scene: config.scene,
    amountYuan: '0.01',
    subject: 'Rilapay 联调商品',
    capabilityText: '加载中…',
    canPay: false,
    reasonText: '',
    paying: false,
    outTradeNo: '',
    errorText: '',
  },

  onLoad() {
    this.loadCapabilities();
  },

  loadCapabilities() {
    api
      .getCapabilities({ channel: config.channel, scene: config.scene })
      .then((data) => {
        const channel = (data.channels || [])[0];
        const scene = channel && (channel.scenes || [])[0];
        const available = !!(scene && scene.available);
        this.setData({
          capabilityText: channel
            ? channel.channel + ' · ' + (scene ? scene.productName : '') + ' → ' + (available ? '可用' : '不可用')
            : '未返回能力数据',
          canPay: available,
          reasonText: available ? '' : ((scene && scene.reasonMessage) || '渠道未开通该产品'),
        });
      })
      .catch((err) => {
        this.setData({
          capabilityText: '能力查询失败：' + err.displayText(),
          canPay: false,
          reasonText: '请检查统一支付服务地址（config/index.js）与网络',
        });
      });
  },

  onAmountInput(e) {
    this.setData({ amountYuan: e.detail.value });
  },

  onSubjectInput(e) {
    this.setData({ subject: e.detail.value });
  },

  onRefreshCapability() {
    this.loadCapabilities();
  },

  onPay() {
    if (this.data.paying) return;

    let amountFen = 0;
    try {
      amountFen = yuanToFen(this.data.amountYuan);
    } catch (e) {
      my.showToast({ content: e.message, type: 'none' });
      return;
    }

    const outTradeNo = newOutTradeNo();
    this.setData({ paying: true, errorText: '', outTradeNo });
    my.showLoading({ content: '下单中' });

    api
      .createPayment({
        outTradeNo,
        channel: config.channel,
        scene: config.scene,
        amount: amountFen,
        currency: 'CNY',
        subject: this.data.subject || 'Rilapay 联调商品',
        appId: config.appId,
      })
      .then((payment) => {
        my.hideLoading();
        this.invokeTradePay(payment, outTradeNo);
      })
      .catch((err) => {
        my.hideLoading();
        this.setData({ paying: false, errorText: err.displayText() });
        my.alert({ title: '下单失败', content: err.displayText() });
      });
  },

  invokeTradePay(payment, outTradeNo) {
    const params = payment.channelParams || {};
    if (payment.nextAction !== 'SDK' || !params.tradeNo) {
      this.setData({ paying: false });
      this.goResult(outTradeNo, '服务端未返回可拉起的 tradeNo（nextAction=' + payment.nextAction + '）');
      return;
    }

    my.tradePay({
      tradeNO: params.tradeNo,
      success: (res) => {
        const code = Number(res.resultCode);
        const text = RESULT_CODE_TEXT[code] || ('resultCode=' + res.resultCode);
        this.setData({ paying: false });
        this.goResult(outTradeNo, text);
      },
      fail: (err) => {
        const message = (err && err.errorMessage) || 'my.tradePay 调用失败';
        this.setData({ paying: false });
        this.goResult(outTradeNo, message);
      },
    });
  },

  goResult(outTradeNo, hint) {
    this.setData({ paying: false });
    my.navigateTo({
      url: '/pages/result/result?outTradeNo=' + outTradeNo + '&hint=' + encodeURIComponent(hint || ''),
    });
  },
});
