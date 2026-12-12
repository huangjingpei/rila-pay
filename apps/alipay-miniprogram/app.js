const config = require('./config/index');

App({
  globalData: {
    config,
    lastOrder: null,
  },

  onLaunch() {
    if (config.env === 'stub') {
      console.warn(
        '[Rilapay] stub 环境 baseUrl=' + config.baseUrl +
        '；tradeNo 为占位值，无法拉起真实支付宝收银台。切换见 config/index.js。'
      );
    }
  },
});
