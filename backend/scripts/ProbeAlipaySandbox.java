import com.graddu.rilapay.common.Crypto;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 支付宝沙箱网关裸探针：只做签名与发送，不校验响应签名。
 * 目的：即使本地配置的「支付宝公钥」还是错的，也能看到支付宝真实的错误码，
 * 从而区分「APPID 无效 / 公钥未上传 / 应用未签约」等不同状态。
 *
 * 用法：
 *   java -cp target/classes;<tmp> ProbeAlipaySandbox <appId> <privateKeyPath> [gatewayUrl]
 */
public class ProbeAlipaySandbox {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: ProbeAlipaySandbox <appId> <privateKeyPath> [gatewayUrl]");
            return;
        }
        String appId = args[0];
        String keyPath = args[1];
        String gateway = args.length > 2 ? args[2]
                : "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

        PrivateKey priv = Crypto.readPrivateKey(keyPath);

        Map<String, String> p = new TreeMap<>();
        p.put("app_id", appId);
        p.put("method", "alipay.trade.query");
        p.put("format", "JSON");
        p.put("charset", "utf-8");
        p.put("sign_type", "RSA2");
        p.put("timestamp", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        p.put("version", "1.0");
        p.put("biz_content", "{\"out_trade_no\":\"PROBE-NOT-EXIST-" + System.currentTimeMillis() + "\"}");

        String content = p.entrySet().stream()
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(priv);
        sig.update(content.getBytes(StandardCharsets.UTF_8));
        String sign = Base64.getEncoder().encodeToString(sig.sign());

        String body = content + "&sign=" + URLEncoder.encode(sign, "UTF-8");

        System.out.println("== POST " + gateway);
        System.out.println("== app_id=" + appId);
        System.out.println("== 签名长度=" + sign.length());

        HttpURLConnection conn = (HttpURLConnection) new URL(gateway).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(25000);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=utf-8");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
        }
        System.out.println("== HTTP " + code);
        System.out.println("== RAW RESPONSE:");
        System.out.println(sb.toString());
    }
}
