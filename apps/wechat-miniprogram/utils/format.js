/** 金额与订单号工具：金额一律以「分」整数参与网络传输，禁止浮点运算（契约 1.5）。 */

function yuanToFen(input) {
  const text = String(input == null ? '' : input).trim();
  if (!/^\d{1,9}(\.\d{1,2})?$/.test(text)) {
    throw new Error('请输入合法金额，最多两位小数');
  }
  const parts = text.split('.');
  const yuan = parseInt(parts[0], 10);
  const cents = parts[1] ? parseInt((parts[1] + '00').slice(0, 2), 10) : 0;
  const fen = yuan * 100 + cents;
  if (!fen || fen < 1) throw new Error('金额必须大于 0');
  return fen;
}

function fenToYuan(fen) {
  const n = Number(fen || 0);
  const sign = n < 0 ? '-' : '';
  const abs = Math.abs(n);
  return sign + Math.floor(abs / 100) + '.' + String(abs % 100).padStart(2, '0');
}

/** outTradeNo：业务前缀 + 时间 + 随机，[A-Za-z0-9] 且 6~32 位（01 §2.8） */
function newOutTradeNo() {
  const d = new Date();
  const pad = (v) => String(v).padStart(2, '0');
  const ts = '' + d.getFullYear() + pad(d.getMonth() + 1) + pad(d.getDate()) +
    pad(d.getHours()) + pad(d.getMinutes()) + pad(d.getSeconds());
  let rand = '';
  for (let i = 0; i < 4; i += 1) {
    rand += 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'.charAt(Math.floor(Math.random() * 36));
  }
  return 'R' + ts + rand;
}

module.exports = { yuanToFen, fenToYuan, newOutTradeNo };
