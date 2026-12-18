package com.zifang.z.oss.spring.provider;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.TreeMap;

/**
 * AWS Signature Version 4 (S3 flavour) 签名实现，不依赖任何第三方 SDK。
 *
 * <p>签名算法见 AWS 文档 "Signature Version 4 for Amazon S3"：
 * <pre>
 * canonicalRequest = method + "\n" + canonicalUri + "\n" + canonicalQuery + "\n"
 *                  + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash
 * stringToSign     = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" + sha256(canonicalRequest)
 * signingKey       = HMAC(HMAC(HMAC(HMAC("AWS4"+secret, date), region), "s3"), "aws4_request")
 * signature        = hex(HMAC(signingKey, stringToSign))
 * </pre>
 *
 * <p>URI 编码按 RFC3986 的 unreserved 集合（{@code A-Z a-z 0-9 - _ . ~}）逐字节编码，
 * 空格一律 {@code %20} 而不是 {@code +} —— 后者是表单编码，S3 会算出不同的签名。
 */
public final class S3RequestSigner {

    public static final String ALGORITHM = "AWS4-HMAC-SHA256";
    public static final String UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD";
    public static final String EMPTY_PAYLOAD_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    public static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    public static final DateTimeFormatter DATE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private S3RequestSigner() {
    }

    public static String sha256Hex(byte[] data) {
        return sha256Hex(data, 0, data.length);
    }

    public static String sha256Hex(byte[] data, int off, int len) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(data, off, len);
            return toHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    /**
     * RFC3986 百分号编码。
     *
     * @param encodeSlash true 时把 {@code /} 也编码（query 值用），false 时保留（对象路径用）
     */
    public static String uriEncode(String value, boolean encodeSlash) {
        if (value == null) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length + 16);
        for (byte raw : bytes) {
            int b = raw & 0xFF;
            if ((b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '~'
                    || (!encodeSlash && b == '/')) {
                sb.append((char) b);
            } else {
                sb.append('%');
                sb.append(HEX[b >>> 4]);
                sb.append(HEX[b & 0x0F]);
            }
        }
        return sb.toString();
    }

    /** 按名称、值排序并编码后的 canonical query string。 */
    public static String canonicalQueryString(Map<String, String> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> e : query.entrySet()) {
            sorted.put(e.getKey() == null ? "" : e.getKey(), e.getValue() == null ? "" : e.getValue());
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(uriEncode(e.getKey(), true));
            sb.append('=');
            sb.append(uriEncode(e.getValue(), true));
        }
        return sb.toString();
    }

    /** 已排序的小写 header 名。 */
    public static String signedHeaders(Map<String, String> headers) {
        StringBuilder sb = new StringBuilder();
        for (String name : new TreeMap<>(lowercase(headers)).keySet()) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(name);
        }
        return sb.toString();
    }

    public static String canonicalHeaders(Map<String, String> headers) {
        Map<String, String> lower = lowercase(headers);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(lower).entrySet()) {
            sb.append(e.getKey()).append(':').append(trimAll(e.getValue())).append('\n');
        }
        return sb.toString();
    }

    public static String canonicalRequest(String method, String canonicalUri, String canonicalQuery,
                                          Map<String, String> headers, String payloadHash) {
        return method + "\n"
                + canonicalUri + "\n"
                + (canonicalQuery == null ? "" : canonicalQuery) + "\n"
                + canonicalHeaders(headers) + "\n"
                + signedHeaders(headers) + "\n"
                + payloadHash;
    }

    public static String scope(Instant now, String region, String service) {
        return DATE_STAMP.format(now) + "/" + region + "/" + service + "/aws4_request";
    }

    public static byte[] signingKey(String secretKey, Instant now, String region, String service) {
        byte[] kDate = hmacSha256(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8),
                DATE_STAMP.format(now));
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, service);
        return hmacSha256(kService, "aws4_request");
    }

    public static String signature(String secretKey, Instant now, String region, String service,
                                   String stringToSign) {
        byte[] key = signingKey(secretKey, now, region, service);
        return toHex(hmacSha256(key, stringToSign));
    }

    public static String signString(String secretKey, Instant now, String region, String service,
                                    String method, String canonicalUri, String canonicalQuery,
                                    Map<String, String> headers, String payloadHash) {
        String canonical = canonicalRequest(method, canonicalUri, canonicalQuery, headers, payloadHash);
        String stringToSign = ALGORITHM + "\n"
                + AMZ_DATE.format(now) + "\n"
                + scope(now, region, service) + "\n"
                + sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
        return signature(secretKey, now, region, service, stringToSign);
    }

    public static String authorizationHeader(String accessKey, String secretKey, Instant now,
                                             String region, String service, String method,
                                             String canonicalUri, String canonicalQuery,
                                             Map<String, String> headers, String payloadHash) {
        Map<String, String> lower = lowercase(headers);
        String sig = signString(secretKey, now, region, service, method, canonicalUri,
                canonicalQuery, lower, payloadHash);
        return ALGORITHM
                + " Credential=" + accessKey + "/" + scope(now, region, service)
                + ", SignedHeaders=" + signedHeaders(lower)
                + ", Signature=" + sig;
    }

    public static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    private static Map<String, String> lowercase(Map<String, String> headers) {
        Map<String, String> out = new TreeMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                out.put(e.getKey().toLowerCase(java.util.Locale.ROOT),
                        e.getValue() == null ? "" : e.getValue());
            }
        }
        return out;
    }

    private static String trimAll(String s) {
        if (s == null) {
            return "";
        }
        return s.trim().replaceAll("\\s+", " ");
    }
}
