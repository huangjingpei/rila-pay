const config = require('../../config/index');
const api = require('../../services/api-client');
const { fenToYuan } = require('../../utils/format');

const STATUS_TEXT = {
  INIT: { text: '待支付', cls: 'status--paying' },
  PAYING: { text: '支付中', cls: 'status--paying' },
  PAID: { text: '支付成功', cls: 'status--paid' },
  CLOSED: { text: '订单已关闭', cls: 'status--closed' },
  REFUNDING: { text: '退款中', cls: 'status--paying' },
  REFUNDED: { text: '已退款', cls: 'status--closed' },
};

const FINAL = ['PAID', 'CLOSED', 'REFUNDED'];

Page({
  data: {
    outTradeNo: '',
    hint: '',
    status: '',
    statusText: '确认中…',
    statusClass: 'status--paying',
    rows: [],
    stale: false,
    queriedAt: '',
    polling: false,
    pollCount: 0,
    maxPoll: config.pollMaxTimes,
    errorText: '',
  },

  onLoad(options) {
    this.timer = null;
    this.setData({
      outTradeNo: options.outTradeNo || '',
      hint: decodeURIComponent(options.hint || ''),
    });
    this.startPolling();
  },

  onUnload() {
    this.stopPolling();
  },

  startPolling() {
    if (!this.data.outTradeNo) {
      this.setData({ errorText: '缺少订单号，无法查询' });
      return;
    }
    this.setData({ polling: true, pollCount: 0, errorText: '' });
    this.poll(false);
  },

  stopPolling() {
    this.setData({ polling: false });
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  },

  poll(manual) {
    api
      .queryPayment(this.data.outTradeNo, !!manual)
      .then((res) => {
        this.render(res);
        if (FINAL.indexOf(res.payment.status) >= 0) {
          this.stopPolling();
          return;
        }
        if (!this.data.polling) return;
        if (this.data.pollCount >= config.pollMaxTimes) {
          this.stopPolling();
          this.setData({ errorText: '轮询已超时（' + config.pollMaxTimes + ' 次），可点击「重新查询」继续确认' });
          return;
        }
        this.setData({ pollCount: this.data.pollCount + 1 });
        this.timer = setTimeout(() => this.poll(false), config.pollIntervalMs);
      })
      .catch((err) => {
        const message = err.displayText ? err.displayText() : err.message || '查询失败';
        this.setData({ errorText: message });
        if (err.retryable && this.data.polling && this.data.pollCount < config.pollMaxTimes) {
          this.setData({ pollCount: this.data.pollCount + 1 });
          this.timer = setTimeout(() => this.poll(false), config.pollIntervalMs);
        } else {
          this.stopPolling();
        }
      });
  },

  render(res) {
    const payment = res.payment;
    const meta = STATUS_TEXT[payment.status] || { text: payment.status, cls: 'status--paying' };
    const rows = [
      { label: '订单号', value: payment.outTradeNo },
      { label: '渠道 / 场景', value: payment.channel + ' / ' + payment.scene },
      { label: '支付状态', value: payment.status },
      { label: '应付金额', value: fenToYuan(payment.amount) + ' 元（' + payment.amount + ' 分）' },
      { label: '实收金额', value: fenToYuan(payment.paidAmount) + ' 元' },
    ];
    if (payment.channelTradeNo) rows.push({ label: '渠道交易号', value: payment.channelTradeNo });
    if (payment.paidAt) rows.push({ label: '支付时间', value: payment.paidAt });
    if (payment.expireAt) rows.push({ label: '过期时间', value: payment.expireAt });

    this.setData({
      status: payment.status,
      statusText: meta.text,
      statusClass: meta.cls,
      rows: rows,
      stale: res.stale,
      queriedAt: res.queriedAt || '',
    });
  },

  onRefresh() {
    this.stopPolling();
    api
      .queryPayment(this.data.outTradeNo, true)
      .then((res) => {
        this.render(res);
        if (FINAL.indexOf(res.payment.status) < 0) {
          this.setData({ hint: '已重新查询，状态仍为 ' + res.payment.status + '，可稍后再查' });
        } else {
          this.setData({ hint: '' });
        }
      })
      .catch((err) => this.setData({ errorText: err.displayText() }));
  },

  onClose() {
    wx.showModal({
      title: '确认关闭订单？',
      content: '将通过 P3 调用统一接口关单（会同时调用渠道关单，避免已关单却仍可支付）。',
      success: (modalRes) => {
        if (!modalRes.confirm) return;
        wx.showLoading({ title: '关单中', mask: true });
        api
          .closePayment(this.data.outTradeNo, 'USER_CANCEL')
          .then((result) => {
            wx.hideLoading();
            this.stopPolling();
            const meta = STATUS_TEXT[result.payment.status] || {
              text: result.payment.status,
              cls: 'status--closed',
            };
            this.setData({
              status: result.payment.status,
              statusText: meta.text,
              statusClass: meta.cls,
              hint: '关单完成（closed=' + result.closed + '）',
              rows: this.data.rows.map((row) =>
                row.label === '支付状态' ? { label: row.label, value: result.payment.status } : row
              ),
            });
          })
          .catch((err) => {
            wx.hideLoading();
            this.setData({ errorText: err.displayText() });
          });
      },
    });
  },

  onBackToMerchant() {
    this.stopPolling();
    wx.navigateBack({
      fail: () => wx.switchTab({ url: '/pages/index/index', fail: () => wx.reLaunch({ url: '/pages/index/index' }) }),
    });
  },
});
