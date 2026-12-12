const config = require('./config/index');

App({
  globalData: {
    config,
    // 最近一次下单信息，供结果页与返回商户页时复用
    lastOrder: null,
  },

  onLaunch() {
    if (config.env === 'stub') {
      console.warn(
        '[Rilapay] 当前为 stub 环境，baseUrl=' + config.baseUrl +
        '；返回的 prepay_id/paySign 均为占位值，真机无法拉起真实收银台。切换方式见 config/index.js。'
      );
    }
  },
});
