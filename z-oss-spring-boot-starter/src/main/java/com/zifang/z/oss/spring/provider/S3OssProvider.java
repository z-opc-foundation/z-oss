package com.zifang.z.oss.spring.provider;

import com.zifang.z.oss.common.enums.BucketAcl;
import com.zifang.z.oss.core.provider.OssObjectSummary;
import com.zifang.z.oss.core.provider.OssProvider;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * S3 协议后端 Provider —— 一套代码对接 AWS S3、MinIO、阿里云 OSS S3 兼容端点、Ceph RGW 等。
 * <p>
 * 不依赖任何第三方对象存储 SDK，底层由 {@link S3ProtocolClient} 用 JDK HttpClient + SigV4
 * 直接说 S3 协议。两者差别只有 {@code endpoint} 与 {@code path-style}：AWS 通常用
 * virtual-hosted（{@code https://bucket.s3.region.amazonaws.com}），自建 MinIO / 网关
 * 通常只能 path-style（{@code http://host:9000/bucket}）。
 *
 * <p>ACL：S3 没有 MinIO/阿里云那套 canned ACL 枚举，权限由 bucket policy 文档表达。
 * {@link #setBucketAcl} 落的是 {@code public-read} / {@code public-read-write} 两档
 * policy，{@code private} 等价于删除 policy（未挂 policy 即私有）。
 */
public class S3OssProvider implements OssProvider {

    private static final Logger log = LogManager.getLogger(S3OssProvider.class);

    /**
     * S3 预签名 URL 的有效期上限（秒）。协议侧硬限 7 天。
     */
    private static final int MAX_PRESIGN_SECONDS = 7 * 24 * 3600;

    private static final String POLICY_VERSION = "2012-10-17";

    private final S3ProtocolClient client;

    private final String bucketPrefix;

    public S3OssProvider(S3OssProperties props) {
        if (props.getEndpoint() == null || props.getEndpoint().trim().isEmpty()) {
            throw new IllegalArgumentException("oss.s3.endpoint 未配置, S3 provider 无法启动");
        }
        this.bucketPrefix = props.getBucketPrefix() == null ? "" : props.getBucketPrefix();
        this.client = new S3ProtocolClient(props);
    }

    /** 便于测试注入自定义客户端（包内可见）。 */
    S3OssProvider(S3ProtocolClient client, String bucketPrefix) {
        this.client = client;
        this.bucketPrefix = bucketPrefix == null ? "" : bucketPrefix;
    }

    @Override
    public String getType() {
        return "s3";
    }

    private static IOException wrap(String op, Exception e) {
        if (e instanceof IOException) {
            return (IOException) e;
        }
        log.error("S3 操作失败: op={}", op, e);
        return new IOException("S3 " + op + " 失败: " + e.getClass().getSimpleName() + ": " + e.getMessage(), e);
    }

    private String realBucket(String bucket) {
        if (bucket == null || bucket.isEmpty()) {
            throw new IllegalArgumentException("bucketName 必填");
        }
        return bucketPrefix + bucket;
    }

    // ==================== 对象操作 ====================

    @Override
    public OssObjectSummary putObject(String bucket, String key, InputStream inputStream,
                                      long size, String contentType) throws IOException {
        if (key == null || key.isEmpty()) {
            throw new IOException("object key must not be empty");
        }
        String b = realBucket(bucket);
        try {
            String etag = client.putObject(b, key, inputStream, contentType);
            // S3 PutObject 响应只有 ETag（无 size/contentType 时靠 HEAD 回读对齐）
            OssObjectSummary st = statObject(bucket, key);
            return new OssObjectSummary(key, st == null ? null : st.getSize(),
                    etag != null ? etag : (st == null ? null : st.getEtag()),
                    contentType, key.endsWith("/"), new Date());
        } catch (Exception e) {
            throw wrap("putObject " + b + "/" + key, e);
        }
    }

    @Override
    public InputStream getObject(String bucket, String key) throws IOException {
        return getObject(bucket, key, -1, -1);
    }

    @Override
    public InputStream getObject(String bucket, String key, long offset, long length) throws IOException {
        try {
            return client.getObject(realBucket(bucket), key, offset, length);
        } catch (Exception e) {
            throw wrap("getObject " + bucket + "/" + key, e);
        }
    }

    @Override
    public void deleteObject(String bucket, String key) throws IOException {
        try {
            client.deleteObject(realBucket(bucket), key);
        } catch (Exception e) {
            throw wrap("deleteObject " + bucket + "/" + key, e);
        }
    }

    @Override
    public boolean doesObjectExist(String bucket, String key) {
        try {
            return client.headObject(realBucket(bucket), key) != null;
        } catch (Exception e) {
            // "不存在"是正常分支，不是错误
            return false;
        }
    }

    @Override
    public OssObjectSummary statObject(String bucket, String key) {
        try {
            S3ProtocolClient.ObjectMeta st = client.headObject(realBucket(bucket), key);
            if (st == null) {
                return null;
            }
            return new OssObjectSummary(key, st.size, st.etag, st.contentType,
                    key != null && key.endsWith("/"),
                    st.lastModified == null ? null : new Date(st.lastModified.getTime()));
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public String generatePresignedUrl(String bucket, String key, int expireSeconds) {
        int expire = expireSeconds <= 0 ? 3600 : Math.min(expireSeconds, MAX_PRESIGN_SECONDS);
        try {
            return client.presignGet(realBucket(bucket), key, expire);
        } catch (Exception e) {
            throw new IllegalStateException("生成预签名 URL 失败: " + bucket + "/" + key, e);
        }
    }

    /** 生成预签名上传 URL（PUT）。 */
    public String generatePresignedPutUrl(String bucket, String key, int expireSeconds) {
        int expire = expireSeconds <= 0 ? 3600 : Math.min(expireSeconds, MAX_PRESIGN_SECONDS);
        return client.presignPut(realBucket(bucket), key, expire);
    }

    @Override
    public List<OssObjectSummary> listObjects(String bucket, String prefix, int maxKeys) {
        List<OssObjectSummary> out = new ArrayList<>();
        try {
            for (S3ProtocolClient.ListedObject it : client.listObjects(realBucket(bucket), prefix, maxKeys)) {
                out.add(new OssObjectSummary(it.key, it.size, it.etag, null,
                        it.folder || (it.key != null && it.key.endsWith("/")),
                        it.lastModified));
            }
        } catch (Exception e) {
            log.error("S3 listObjects 失败: bucket={}", bucket, e);
            return Collections.emptyList();
        }
        return out;
    }

    // ==================== 桶操作 ====================

    @Override
    public void createBucket(String bucket, String region, String acl) throws IOException {
        String b = realBucket(bucket);
        try {
            client.createBucket(b, region);
            if (acl != null && !acl.isEmpty()) {
                setBucketAcl(bucket, acl);
            }
        } catch (Exception e) {
            throw wrap("createBucket " + b, e);
        }
    }

    @Override
    public void deleteBucket(String bucket) throws IOException {
        try {
            client.deleteBucket(realBucket(bucket));
        } catch (Exception e) {
            throw wrap("deleteBucket " + bucket, e);
        }
    }

    @Override
    public boolean doesBucketExist(String bucket) {
        try {
            return client.bucketExists(realBucket(bucket));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public List<String> listBuckets() {
        List<String> names = new ArrayList<>();
        try {
            names.addAll(client.listBuckets());
        } catch (Exception e) {
            log.error("S3 listBuckets 失败", e);
            return Collections.emptyList();
        }
        if (bucketPrefix.isEmpty()) {
            return names;
        }
        // 有前缀时只把"去掉前缀后仍是自己建的桶"报给业务层
        List<String> stripped = new ArrayList<>();
        for (String n : names) {
            if (n.startsWith(bucketPrefix)) {
                stripped.add(n.substring(bucketPrefix.length()));
            }
        }
        return stripped;
    }

    @Override
    public void setBucketAcl(String bucket, String acl) {
        String b = realBucket(bucket);
        if (acl == null || BucketAcl.PRIVATE.getCode().equals(acl)) {
            // S3 里"私有"就是没有 policy，不需要显式落一份 deny-all 文档
            try {
                client.deleteBucketPolicy(b);
            } catch (Exception e) {
                log.debug("删除 bucket policy 失败(桶上本来就没有): {}", b, e);
            }
            return;
        }
        String principal = BucketAcl.PUBLIC_READ_WRITE.getCode().equals(acl) ? "*" : null;
        String resource = "arn:aws:s3:::" + b + "/*";
        String actions = principal == null
                ? "[\"s3:GetObject\"]"
                : "[\"s3:GetObject\",\"s3:PutObject\",\"s3:DeleteObject\"]";
        String policy = "{"
                + "\"Version\":\"" + POLICY_VERSION + "\","
                + "\"Statement\":[{"
                + "\"Effect\":\"Allow\","
                + "\"Principal\":{\"AWS\":[" + (principal == null ? "*" : principal) + "]},"
                + "\"Action\":" + actions + ","
                + "\"Resource\":[\"" + resource + "\"]"
                + "}]}";
        try {
            client.putBucketPolicy(b, policy);
        } catch (Exception e) {
            throw new IllegalStateException("设置 bucket policy 失败: " + b + " acl=" + acl, e);
        }
    }

    @Override
    public String getBucketAcl(String bucket) {
        String b = realBucket(bucket);
        try {
            String policy = client.getBucketPolicy(b);
            if (policy == null || policy.isEmpty()) {
                return BucketAcl.PRIVATE.getCode();
            }
            return policy.contains("s3:PutObject")
                    ? BucketAcl.PUBLIC_READ_WRITE.getCode()
                    : BucketAcl.PUBLIC_READ.getCode();
        } catch (Exception e) {
            return BucketAcl.PRIVATE.getCode();
        }
    }

    // ==================== 服务端复制 / 批量 ====================

    @Override
    public OssObjectSummary copyObject(String sourceBucket, String sourceKey,
                                       String destBucket, String destKey) throws IOException {
        // S3 有真 CopyObject，不是"下载再上传"
        try {
            String etag = client.copyObject(realBucket(sourceBucket), sourceKey,
                    realBucket(destBucket), destKey);
            OssObjectSummary st = statObject(destBucket, destKey);
            return new OssObjectSummary(destKey, st == null ? null : st.getSize(),
                    etag != null ? etag : (st == null ? null : st.getEtag()),
                    st == null ? null : st.getContentType(),
                    destKey.endsWith("/"), new Date());
        } catch (Exception e) {
            throw wrap("copyObject " + sourceBucket + "/" + sourceKey + " -> "
                    + destBucket + "/" + destKey, e);
        }
    }

    @Override
    public List<String> batchDeleteObjects(String bucket, List<String> keys) throws IOException {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        // S3 的 DeleteObjects 对不存在的 key 也回成功，直接原样返回会和 local 后端
        // "只报真正删掉的"契约不一致，因此先按存在性过滤。
        List<String> existing = new ArrayList<>();
        for (String k : keys) {
            if (doesObjectExist(bucket, k)) {
                existing.add(k);
            }
        }
        if (existing.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> deleted = new ArrayList<>(existing);
        try {
            Set<String> failed = client.deleteObjects(realBucket(bucket), existing);
            if (failed != null && !failed.isEmpty()) {
                for (String key : new LinkedHashSet<>(failed)) {
                    // 静默语义：单个失败不影响整批，但失败的那个不能算进"已删除"
                    log.warn("S3 批量删除失败: bucket={} key={}", bucket, key);
                    deleted.remove(key);
                }
            }
            return deleted;
        } catch (Exception e) {
            throw wrap("batchDeleteObjects " + bucket, e);
        }
    }

    // ==================== 分片上传 ====================

    /**
     * 分片上传（CreateMultipartUpload / UploadPart / CompleteMultipartUpload）当前
     * 不在最小协议适配范围内，保持基类显式报"不支持"，避免大文件被静默读入内存。
     */
    @Override
    public String initiateMultipartUpload(String bucket, String key, String contentType) {
        throw new UnsupportedOperationException(
                "Provider 's3' 不支持分片上传（当前 S3 协议适配仅实现单次 PUT 上传）");
    }
}
