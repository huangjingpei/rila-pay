const config = require('../../config/index');
const api = require('../../services/api-client');
const { yuanToFen, newOutTradeNo } = require('../../utils/format');

Page({
  data: {
    env: config.env,
    baseUrl: config.baseUrl,
    channel: config.channel,
    scene: config.scene,
    appId: config.appId,
    openId: config.openId,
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
      wx.showToast({ title: e.message, icon: 'none' });
      return;
    }

    const outTradeNo = newOutTradeNo();
    this.setData({ paying: true, errorText: '', outTradeNo });
    wx.showLoading({ title: '下单中', mask: true });

    api
      .createPayment({
        outTradeNo,
        channel: config.channel,
        scene: config.scene,
        amount: amountFen,
        currency: 'CNY',
        subject: this.data.subject || 'Rilapay 联调商品',
        openId: this.data.openId,
        appId: config.appId,
      })
      .then((payment) => {
        wx.hideLoading();
        this.invokeWxPay(payment, outTradeNo);
      })
      .catch((err) => {
        wx.hideLoading();
        this.setData({ paying: false, errorText: err.displayText() });
        wx.showModal({ title: '下单失败', content: err.displayText(), showCancel: false });
      });
  },

  invokeWxPay(payment, outTradeNo) {
    const params = payment.channelParams || {};
    if (payment.nextAction !== 'SDK') {
      this.setData({ paying: false });
      this.goResult(outTradeNo, '服务端返回 nextAction=' + payment.nextAction + '，已跳转结果确认');
      return;
    }

    wx.requestPayment({
      timeStamp: String(params.timeStamp || ''),
      nonceStr: params.nonceStr,
      package: params.package,
      signType: params.signType || 'RSA',
      paySign: params.paySign,
      success: () => {
        // 仅作为「用户已走完收银台」的提示，不作为支付成功依据
        this.setData({ paying: false });
        this.goResult(outTradeNo, 'wx.requestPayment 已返回成功（待服务端确认）');
      },
      fail: (err) => {
        const message = (err && err.errMsg) || '未知错误';
        const cancelled = message.indexOf('cancel') >= 0;
        this.setData({ paying: false });
        this.goResult(outTradeNo, cancelled ? '用户已取消支付' : '调起支付失败：' + message);
      },
    });
  },

  goResult(outTradeNo, hint) {
    this.setData({ paying: false });
    wx.navigateTo({
      url: '/pages/result/result?outTradeNo=' + outTradeNo + '&hint=' + encodeURIComponent(hint || ''),
    });
  },
});
