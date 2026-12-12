package com.graddu.rilapay.common;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * 签名/验签/摘要工具。金额与订单相关的逻辑不放这里，保持纯函数。
 */
public final class Crypto {

    private Crypto() {
    }

    public static String sha256Hex(String data) {
        return hex(sha256(data.getBytes(StandardCharsets.UTF_8)));
    }

    public static String sha256Hex(byte[] data) {
        return hex(sha256(data));
    }

    public static String sha256Base64(byte[] data) {
        return Base64.getEncoder().encodeToString(sha256(data));
    }

    public static String hmacSha256Base64(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", e);
        }
    }

    public static String signSha256Rsa(PrivateKey privateKey, String data) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception e) {
            throw new IllegalStateException("RSA 签名失败", e);
        }
    }

    public static boolean verifySha256Rsa(PublicKey publicKey, String data, String signBase64) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(publicKey);
            signature.update(data.getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(signBase64));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 支持三种输入：PEM 内容、PEM 文件路径、纯 Base64（单行私钥/公钥）。
     */
    public static PrivateKey readPrivateKey(String pemOrPath) {
        try {
            byte[] der = Base64.getDecoder().decode(stripPem(read(pemOrPath), "PRIVATE KEY"));
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalArgumentException("私钥读取失败（需 PKCS8 格式，可传文件路径或 PEM 内容）", e);
        }
    }

    public static PublicKey readPublicKey(String pemOrPath) {
        try {
            byte[] der = Base64.getDecoder().decode(stripPem(read(pemOrPath), "PUBLIC KEY"));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalArgumentException("公钥读取失败（需 X.509 / PEM 格式）", e);
        }
    }

    /**
     * 读取密钥原文并去掉 PEM 头尾与空白，供只接受纯 Base64 的 SDK（如支付宝 DefaultAlipayClient）使用。
     */
    public static String readKeyText(String pemOrPath) {
        String content = read(pemOrPath);
        return content.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", "");
    }

    public static KeyPair generateRsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("生成 RSA 密钥对失败", e);
        }
    }

    public static String toPem(String type, byte[] encoded) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n";
    }

    private static String read(String pemOrPath) {
        if (pemOrPath == null || pemOrPath.isBlank()) {
            throw new IllegalArgumentException("密钥内容为空");
        }
        if (pemOrPath.contains("BEGIN")) {
            return pemOrPath;
        }
        Path path = Path.of(pemOrPath);
        if (Files.exists(path)) {
            try {
                return Files.readString(path, StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new IllegalArgumentException("读取密钥文件失败: " + pemOrPath, e);
            }
        }
        return pemOrPath;
    }

    private static String stripPem(String pem, String type) {
        return pem.replace("-----BEGIN " + type + "-----", "")
                .replace("-----BEGIN RSA " + type + "-----", "")
                .replace("-----END " + type + "-----", "")
                .replace("-----END RSA " + type + "-----", "")
                .replaceAll("\\s", "");
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
