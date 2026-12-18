package com.zifang.z.oss.spring.provider;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 基于 JDK {@link HttpClient} 的最小 S3 协议客户端（AWS SigV4）。
 *
 * <p>只实现 z-oss 真正用到的 S3 REST API：对象 PUT/GET/HEAD/DELETE、ListObjectsV2、
 * CopyObject、DeleteObjects、桶 CRUD、桶 policy（ACL 载体）以及预签名 GET/PUT。
 * 同时支持 path-style（自建 MinIO / 网关常见）与 virtual-hosted style（AWS 官方域名），
 * endpoint 完全可配，不写死任何凭据或域名。
 */
public class S3ProtocolClient {

    private static final int MAX_PRESIGN_SECONDS = 7 * 24 * 3600;

    private final URI endpoint;
    private final String scheme;
    private final String endpointHost;
    private final String portSuffix;
    private final String hostHeader;
    private final String basePath;
    private final String accessKey;
    private final String secretKey;
    private final String sessionToken;
    private final String region;
    private final boolean pathStyle;
    private final int readWriteTimeoutMs;
    private final HttpClient http;

    public S3ProtocolClient(S3OssProperties props) {
        if (props.getEndpoint() == null || props.getEndpoint().trim().isEmpty()) {
            throw new IllegalArgumentException("oss.s3.endpoint 未配置, S3 provider 无法启动");
        }
        String ep = props.getEndpoint().trim();
        if (!ep.startsWith("http://") && !ep.startsWith("https://")) {
            // 与 MinIO/aws CLI 的容错口径一致：没写协议时按 http 处理
            ep = "http://" + ep;
        }
        while (ep.endsWith("/")) {
            ep = ep.substring(0, ep.length() - 1);
        }
        this.endpoint = URI.create(ep);
        if (endpoint.getHost() == null || endpoint.getHost().isEmpty()) {
            throw new IllegalArgumentException("oss.s3.endpoint 不合法，缺少 host: " + props.getEndpoint());
        }
        this.scheme = endpoint.getScheme();
        this.endpointHost = endpoint.getHost();
        int port = endpoint.getPort();
        int defaultPort = "https".equalsIgnoreCase(scheme) ? 443 : 80;
        this.portSuffix = (port != -1 && port != defaultPort) ? ":" + port : "";
        this.hostHeader = endpointHost + portSuffix;
        String rawPath = endpoint.getRawPath();
        if (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) {
            this.basePath = "";
        } else {
            this.basePath = rawPath.endsWith("/") ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        }
        this.accessKey = props.getAccessKey() == null ? "" : props.getAccessKey();
        this.secretKey = props.getSecretKey() == null ? "" : props.getSecretKey();
        this.sessionToken = props.getSessionToken();
        this.region = (props.getRegion() == null || props.getRegion().trim().isEmpty())
                ? "us-east-1" : props.getRegion().trim();
        this.pathStyle = props.isPathStyleAccess();
        this.readWriteTimeoutMs = props.getReadWriteTimeoutMs() > 0
                ? props.getReadWriteTimeoutMs() : 60_000;
        int connectMs = props.getConnectTimeoutMs() > 0 ? props.getConnectTimeoutMs() : 10_000;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    // ==================== 路径解析（path-style / virtual-hosted） ====================

    /** 请求目标：Host 头与已编码的 canonical path。包可见，便于单测直接断言两种寻址风格。 */
    static final class RequestTarget {
        final String hostHeader;
        final String canonicalUri;

        RequestTarget(String hostHeader, String canonicalUri) {
            this.hostHeader = hostHeader;
            this.canonicalUri = canonicalUri;
        }
    }

    RequestTarget resolveTarget(String bucket, String key) {
        if (bucket == null || bucket.isEmpty()) {
            return new RequestTarget(hostHeader, basePath + "/");
        }
        String encodedKey = key == null ? "" : S3RequestSigner.uriEncode(key, false);
        if (pathStyle) {
            String path = basePath + "/" + S3RequestSigner.uriEncode(bucket, true);
            if (!encodedKey.isEmpty()) {
                path = path + "/" + encodedKey;
            }
            return new RequestTarget(hostHeader, path);
        }
        String virtualHost = S3RequestSigner.uriEncode(bucket, true) + "." + endpointHost + portSuffix;
        String path = basePath + "/" + encodedKey;
        return new RequestTarget(virtualHost, path);
    }

    String hostHeader() {
        return hostHeader;
    }

    // ==================== 对象操作 ====================

    /** 上传对象（先落临时文件算 SHA-256，支持未知长度的流式上传）。返回响应里的 ETag。 */
    public String putObject(String bucket, String key, InputStream in, String contentType) throws IOException {
        Path tmp = Files.createTempFile("zoss-s3-put-", ".tmp");
        String payloadHash;
        try {
            payloadHash = spoolAndHash(in, tmp);
            Map<String, String> headers = new LinkedHashMap<>();
            if (contentType != null && !contentType.isEmpty()) {
                headers.put("Content-Type", contentType);
            }
            HttpRequest req = buildRequest("PUT", bucket, key, Collections.emptyMap(),
                    headers, payloadHash, HttpRequest.BodyPublishers.ofFile(tmp), Instant.now());
            HttpResponse<byte[]> resp = sendBytes(req);
            requireSuccess("putObject " + bucket + "/" + key, resp);
            return stripQuotes(header(resp, "ETag"));
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    public InputStream getObject(String bucket, String key, long offset, long length) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        if (offset > 0 || length >= 0) {
            headers.put("Range", rangeHeader(offset, length));
        }
        HttpRequest req = buildRequest("GET", bucket, key, Collections.emptyMap(),
                headers, S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<InputStream> resp = sendStream(req);
        if (resp.statusCode() / 100 != 2) {
            throw error("getObject " + bucket + "/" + key, resp.statusCode(), readAllQuietly(resp.body()));
        }
        return resp.body();
    }

    private static String rangeHeader(long offset, long length) {
        long start = Math.max(0, offset);
        if (length < 0) {
            return "bytes=" + start + "-";
        }
        return "bytes=" + start + "-" + (start + length - 1);
    }

    public ObjectMeta headObject(String bucket, String key) throws IOException {
        HttpRequest req = buildRequest("HEAD", bucket, key, Collections.emptyMap(),
                Collections.emptyMap(), S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<Void> resp = sendDiscarding(req);
        if (resp.statusCode() / 100 != 2) {
            return null;
        }
        long size = 0;
        String len = header(resp, "Content-Length");
        if (len != null && !len.isEmpty()) {
            try {
                size = Long.parseLong(len.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        Date lastModified = null;
        String lm = header(resp, "Last-Modified");
        if (lm != null && !lm.isEmpty()) {
            try {
                lastModified = Date.from(ZonedDateTime.parse(lm, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant());
            } catch (Exception ignored) {
            }
        }
        return new ObjectMeta(key, size, stripQuotes(header(resp, "ETag")),
                header(resp, "Content-Type"), lastModified);
    }

    public void deleteObject(String bucket, String key) throws IOException {
        HttpRequest req = buildRequest("DELETE", bucket, key, Collections.emptyMap(),
                Collections.emptyMap(), S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        if (resp.statusCode() / 100 != 2 && resp.statusCode() != 404) {
            throw error("deleteObject " + bucket + "/" + key, resp.statusCode(), resp.body());
        }
    }

    public List<ListedObject> listObjects(String bucket, String prefix, int maxKeys) throws IOException {
        List<ListedObject> out = new ArrayList<>();
        String continuation = null;
        while (true) {
            Map<String, String> query = new TreeMap<>();
            query.put("list-type", "2");
            if (prefix != null && !prefix.isEmpty()) {
                query.put("prefix", prefix);
            }
            int remaining = maxKeys > 0 ? maxKeys - out.size() : 1000;
            if (remaining <= 0) {
                break;
            }
            query.put("max-keys", String.valueOf(Math.min(1000, remaining)));
            if (continuation != null) {
                query.put("continuation-token", continuation);
            }
            HttpRequest req = buildRequest("GET", bucket, null, query,
                    Collections.emptyMap(), S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                    HttpRequest.BodyPublishers.noBody(), Instant.now());
            HttpResponse<byte[]> resp = sendBytes(req);
            requireSuccess("listObjects " + bucket, resp);
            Document doc = parseXml(resp.body());
            Element root = doc.getDocumentElement();
            for (Element contents : directChildren(root, "Contents")) {
                String key = textOf(contents, "Key");
                long size = parseLong(textOf(contents, "Size"), 0L);
                String etag = stripQuotes(textOf(contents, "ETag"));
                Date lm = parseIsoDate(textOf(contents, "LastModified"));
                boolean folder = key != null && key.endsWith("/");
                out.add(new ListedObject(key, size, etag, folder, lm));
            }
            boolean truncated = "true".equalsIgnoreCase(textOf(root, "IsTruncated"));
            String next = textOf(root, "NextContinuationToken");
            if (!truncated || next == null || next.isEmpty() || maxKeys > 0 && out.size() >= maxKeys) {
                break;
            }
            continuation = next;
        }
        return out;
    }

    // ==================== 桶操作 ====================

    public void createBucket(String bucket, String regionForLocation) throws IOException {
        String xml = null;
        if (regionForLocation != null && !regionForLocation.trim().isEmpty()
                && !"us-east-1".equalsIgnoreCase(regionForLocation.trim())) {
            xml = "<CreateBucketConfiguration xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">"
                    + "<LocationConstraint>" + xmlEscape(regionForLocation.trim())
                    + "</LocationConstraint></CreateBucketConfiguration>";
        }
        byte[] body = xml == null ? new byte[0] : xml.getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new LinkedHashMap<>();
        if (xml != null) {
            headers.put("Content-Type", "application/xml");
        }
        HttpRequest req = buildRequest("PUT", bucket, null, Collections.emptyMap(), headers,
                S3RequestSigner.sha256Hex(body), HttpRequest.BodyPublishers.ofByteArray(body), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        requireSuccess("createBucket " + bucket, resp);
    }

    public void deleteBucket(String bucket) throws IOException {
        HttpRequest req = buildRequest("DELETE", bucket, null, Collections.emptyMap(),
                Collections.emptyMap(), S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        if (resp.statusCode() / 100 != 2 && resp.statusCode() != 404) {
            throw error("deleteBucket " + bucket, resp.statusCode(), resp.body());
        }
    }

    public boolean bucketExists(String bucket) throws IOException {
        HttpRequest req = buildRequest("HEAD", bucket, null, Collections.emptyMap(),
                Collections.emptyMap(), S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<Void> resp = sendDiscarding(req);
        return resp.statusCode() / 100 == 2;
    }

    public List<String> listBuckets() throws IOException {
        HttpRequest req = buildRequest("GET", null, null, Collections.emptyMap(),
                Collections.emptyMap(), S3RequestSigner.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        requireSuccess("listBuckets", resp);
        Document doc = parseXml(resp.body());
        List<String> names = new ArrayList<>();
        for (Element b : descendants(doc.getDocumentElement(), "Bucket")) {
            String name = textOf(b, "Name");
            if (name != null && !name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    public void putBucketPolicy(String bucket, String policy) throws IOException {
        byte[] body = policy.getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        HttpRequest req = buildRequest("PUT", bucket, null,
                Collections.singletonMap("policy", ""), headers,
                S3RequestSigner.sha256Hex(body), HttpRequest.BodyPublishers.ofByteArray(body), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        requireSuccess("putBucketPolicy " + bucket, resp);
    }

    public String getBucketPolicy(String bucket) throws IOException {
        HttpRequest req = buildRequest("GET", bucket, null,
                Collections.singletonMap("policy", ""), Collections.emptyMap(),
                S3RequestSigner.EMPTY_PAYLOAD_SHA256, HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        if (resp.statusCode() / 100 != 2) {
            return null;
        }
        return new String(resp.body(), StandardCharsets.UTF_8);
    }

    public void deleteBucketPolicy(String bucket) throws IOException {
        HttpRequest req = buildRequest("DELETE", bucket, null,
                Collections.singletonMap("policy", ""), Collections.emptyMap(),
                S3RequestSigner.EMPTY_PAYLOAD_SHA256, HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        if (resp.statusCode() / 100 != 2 && resp.statusCode() != 404) {
            throw error("deleteBucketPolicy " + bucket, resp.statusCode(), resp.body());
        }
    }

    // ==================== 服务端复制 / 批量删除 ====================

    public String copyObject(String sourceBucket, String sourceKey, String destBucket, String destKey)
            throws IOException {
        String copySource = "/" + S3RequestSigner.uriEncode(sourceBucket, true)
                + "/" + S3RequestSigner.uriEncode(sourceKey == null ? "" : sourceKey, false);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-amz-copy-source", copySource);
        HttpRequest req = buildRequest("PUT", destBucket, destKey, Collections.emptyMap(), headers,
                S3RequestSigner.EMPTY_PAYLOAD_SHA256, HttpRequest.BodyPublishers.noBody(), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        requireSuccess("copyObject " + sourceBucket + "/" + sourceKey, resp);
        try {
            Document doc = parseXml(resp.body());
            Element copyResult = firstDescendant(doc.getDocumentElement(), "CopyObjectResult");
            if (copyResult != null) {
                return stripQuotes(textOf(copyResult, "ETag"));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 发送 S3 DeleteObjects，返回服务端报告失败的 key 集合（静默模式的 Error 项）。 */
    public Set<String> deleteObjects(String bucket, List<String> keys) throws IOException {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptySet();
        }
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
        xml.append("<Delete><Quiet>false</Quiet>");
        for (String key : keys) {
            xml.append("<Object><Key>").append(xmlEscape(key)).append("</Key></Object>");
        }
        xml.append("</Delete>");
        byte[] body = xml.toString().getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/xml");
        headers.put("Content-MD5", Base64.getEncoder().encodeToString(md5(body)));
        HttpRequest req = buildRequest("POST", bucket, null,
                Collections.singletonMap("delete", ""), headers,
                S3RequestSigner.sha256Hex(body), HttpRequest.BodyPublishers.ofByteArray(body), Instant.now());
        HttpResponse<byte[]> resp = sendBytes(req);
        requireSuccess("deleteObjects " + bucket, resp);
        Set<String> failed = new LinkedHashSet<>();
        Document doc = parseXml(resp.body());
        for (Element err : directChildren(doc.getDocumentElement(), "Error")) {
            String key = textOf(err, "Key");
            if (key != null) {
                failed.add(key);
            }
        }
        return failed;
    }

    // ==================== 预签名 URL ====================

    public String presignGet(String bucket, String key, int expireSeconds) {
        return presign("GET", bucket, key, expireSeconds, Instant.now());
    }

    public String presignPut(String bucket, String key, int expireSeconds) {
        return presign("PUT", bucket, key, expireSeconds, Instant.now());
    }

    String presign(String method, String bucket, String key, int expireSeconds, Instant now) {
        int expire = expireSeconds <= 0 ? 3600 : Math.min(expireSeconds, MAX_PRESIGN_SECONDS);
        RequestTarget target = resolveTarget(bucket, key);
        Map<String, String> query = new TreeMap<>();
        query.put("X-Amz-Algorithm", S3RequestSigner.ALGORITHM);
        query.put("X-Amz-Credential", accessKey + "/" + S3RequestSigner.scope(now, region, "s3"));
        query.put("X-Amz-Date", S3RequestSigner.AMZ_DATE.format(now));
        query.put("X-Amz-Expires", String.valueOf(expire));
        query.put("X-Amz-SignedHeaders", "host");
        if (sessionToken != null && !sessionToken.isEmpty()) {
            query.put("X-Amz-Security-Token", sessionToken);
        }
        String canonicalQuery = S3RequestSigner.canonicalQueryString(query);
        Map<String, String> headers = HashMapHost(target.hostHeader);
        String sig = S3RequestSigner.signString(secretKey, now, region, "s3", method,
                target.canonicalUri, canonicalQuery, headers, S3RequestSigner.UNSIGNED_PAYLOAD);
        return scheme + "://" + target.hostHeader + target.canonicalUri
                + "?" + canonicalQuery + "&X-Amz-Signature=" + sig;
    }

    private static Map<String, String> HashMapHost(String host) {
        Map<String, String> m = new TreeMap<>();
        m.put("host", host);
        return m;
    }

    // ==================== 请求构建 / 发送 ====================

    private HttpRequest buildRequest(String method, String bucket, String key,
                                     Map<String, String> query, Map<String, String> headers,
                                     String payloadHash,
                                     HttpRequest.BodyPublisher body, Instant now) {
        RequestTarget target = resolveTarget(bucket, key);
        String canonicalQuery = S3RequestSigner.canonicalQueryString(query);
        String date = S3RequestSigner.AMZ_DATE.format(now);

        Map<String, String> signHeaders = new TreeMap<>();
        signHeaders.put("host", target.hostHeader);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            signHeaders.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue());
        }
        signHeaders.put("x-amz-content-sha256", payloadHash);
        signHeaders.put("x-amz-date", date);
        if (sessionToken != null && !sessionToken.isEmpty()) {
            signHeaders.put("x-amz-security-token", sessionToken);
        }
        String authorization = S3RequestSigner.authorizationHeader(accessKey, secretKey, now,
                region, "s3", method, target.canonicalUri, canonicalQuery, signHeaders, payloadHash);

        String url = scheme + "://" + target.hostHeader + target.canonicalUri
                + (canonicalQuery.isEmpty() ? "" : "?" + canonicalQuery);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(readWriteTimeoutMs));
        for (Map.Entry<String, String> e : headers.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        if (sessionToken != null && !sessionToken.isEmpty()) {
            b.header("x-amz-security-token", sessionToken);
        }
        b.header("x-amz-date", date);
        b.header("x-amz-content-sha256", payloadHash);
        b.header("Authorization", authorization);
        b.method(method, body);
        return b.build();
    }

    private HttpResponse<byte[]> sendBytes(HttpRequest req) throws IOException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("S3 请求被中断: " + req.method() + " " + req.uri(), e);
        }
    }

    private HttpResponse<InputStream> sendStream(HttpRequest req) throws IOException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("S3 请求被中断: " + req.method() + " " + req.uri(), e);
        }
    }

    private HttpResponse<Void> sendDiscarding(HttpRequest req) throws IOException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("S3 请求被中断: " + req.method() + " " + req.uri(), e);
        }
    }

    private static void requireSuccess(String op, HttpResponse<byte[]> resp) throws IOException {
        if (resp.statusCode() / 100 != 2) {
            throw error(op, resp.statusCode(), resp.body());
        }
    }

    private static IOException error(String op, int status, byte[] body) {
        String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
        if (text.length() > 600) {
            text = text.substring(0, 600) + "...";
        }
        return new IOException("S3 " + op + " 失败: HTTP " + status
                + (text.isEmpty() ? "" : " " + text));
    }

    private static String header(HttpResponse<?> resp, String name) {
        return resp.headers().firstValue(name).orElse(null);
    }

    private static String stripQuotes(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static String spoolAndHash(InputStream in, Path tmp) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long total = 0;
            try (OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                    total += n;
                }
            }
            return S3RequestSigner.toHex(md.digest());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("S3 上传临时文件或摘要计算失败", e);
        }
    }

    private static byte[] md5(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("MD5").digest(data);
        } catch (Exception e) {
            throw new IOException("MD5 不可用", e);
        }
    }

    private static byte[] readAllQuietly(InputStream in) {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static Document parseXml(byte[] data) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setExpandEntityReferences(false);
            try {
                f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Exception ignored) {
            }
            DocumentBuilder builder = f.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(data));
        } catch (Exception e) {
            throw new IOException("S3 XML 响应解析失败: " + e.getMessage(), e);
        }
    }

    private static List<Element> directChildren(Element parent, String localName) {
        List<Element> out = new ArrayList<>();
        if (parent == null) {
            return out;
        }
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && matches(n, localName)) {
                out.add((Element) n);
            }
        }
        return out;
    }

    private static List<Element> descendants(Element root, String localName) {
        List<Element> out = new ArrayList<>();
        collect(root, localName, out);
        return out;
    }

    private static void collect(Element parent, String localName, List<Element> out) {
        if (parent == null) {
            return;
        }
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                if (matches(n, localName)) {
                    out.add((Element) n);
                }
                collect((Element) n, localName, out);
            }
        }
    }

    private static Element firstDescendant(Element root, String localName) {
        List<Element> list = descendants(root, localName);
        return list.isEmpty() ? null : list.get(0);
    }

    private static boolean matches(Node node, String localName) {
        String ln = node.getLocalName();
        if (ln != null) {
            return localName.equals(ln);
        }
        return localName.equals(node.getNodeName());
    }

    private static String textOf(Element parent, String localName) {
        Element e = firstDescendant(parent, localName);
        if (e == null && parent != null && matches(parent, localName)) {
            e = parent;
        }
        return e == null ? null : e.getTextContent();
    }

    private static long parseLong(String s, long def) {
        if (s == null || s.trim().isEmpty()) {
            return def;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static Date parseIsoDate(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return Date.from(ZonedDateTime.parse(s.trim(), DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant());
        } catch (Exception ignored) {
        }
        try {
            return Date.from(Instant.parse(s.trim()));
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String xmlEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    /** HEAD 对象返回的元数据。 */
    public static final class ObjectMeta {
        public final String key;
        public final long size;
        public final String etag;
        public final String contentType;
        public final Date lastModified;

        public ObjectMeta(String key, long size, String etag, String contentType, Date lastModified) {
            this.key = key;
            this.size = size;
            this.etag = etag;
            this.contentType = contentType;
            this.lastModified = lastModified;
        }
    }

    /** ListObjectsV2 的一条记录。 */
    public static final class ListedObject {
        public final String key;
        public final long size;
        public final String etag;
        public final boolean folder;
        public final Date lastModified;

        public ListedObject(String key, long size, String etag, boolean folder, Date lastModified) {
            this.key = key;
            this.size = size;
            this.etag = etag;
            this.folder = folder;
            this.lastModified = lastModified;
        }
    }
}
