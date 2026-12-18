package com.zifang.z.oss.core.domain.service.impl;

import com.zifang.z.meta.api.annotation.BizMethod;
import com.zifang.z.oss.common.enums.BucketAcl;
import com.zifang.z.oss.common.exception.BucketException;
import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.mapper.OssBucketMapper;
import com.zifang.z.oss.core.domain.service.IOssBucketService;
import com.zifang.z.oss.core.domain.support.AbstractRepositoryService;
import com.zifang.z.oss.core.metadata.OssMetadataRepository;
import com.zifang.z.oss.core.provider.OssProvider;
import com.zifang.z.oss.core.provider.OssProviderManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 桶服务实现（基于 OssProvider + 元数据仓储）
 */
@Service
public class OssBucketServiceImpl extends AbstractRepositoryService<OssBucket, OssBucketMapper>
        implements IOssBucketService {

    private static final Logger log = LogManager.getLogger(OssBucketServiceImpl.class);

    private final OssProviderManager providerManager;
    private final OssMetadataRepository metadataRepository;

    public OssBucketServiceImpl(OssProviderManager providerManager,
                                OssMetadataRepository metadataRepository,
                                ObjectProvider<OssBucketMapper> mapperProvider) {
        super(OssBucket.class, mapperProvider.getIfAvailable());
        this.providerManager = providerManager;
        this.metadataRepository = metadataRepository;
    }

    @Override
    @BizMethod(name = "createBucket", module = "z-oss", description = "", operation = BizMethod.Operation.CREATE)
    public OssBucket createBucket(String name, Long userId) {
        validateBucketName(name);

        // 业务侧查重
        OssBucket existBucket = metadataRepository.findBucket(name, userId);
        if (existBucket != null) {
            throw new BucketException("Bucket already exists: " + name);
        }

        // 物理层创建桶
        OssProvider provider = providerManager.provider();
        // 元数据行已经逻辑删除、但物理目录还留着（孤儿目录）时，
        // 直接建会撞 provider 的 "Bucket already exists"，而 deleteBucket 又因为
        // 查不到活行而删不掉 —— 这个桶名就永久占死了。先清孤儿目录再建。
        if (provider.doesBucketExist(name)) {
            try {
                provider.deleteBucket(name);
            } catch (IOException e) {
                throw new BucketException("同名桶的残留目录清理失败: " + e.getMessage());
            }
        }
        try {
            provider.createBucket(name, "default", BucketAcl.PRIVATE.getCode());
        } catch (IOException e) {
            log.error("Provider 创建桶失败 [provider={}]: {}", provider.getType(), e.getMessage());
            throw new BucketException("创建桶失败: " + e.getMessage());
        }

        // 写元数据
        OssBucket bucket = new OssBucket();
        bucket.setName(name);
        bucket.setUserId(userId);
        bucket.setRegion("default");
        bucket.setAcl(BucketAcl.PRIVATE.getCode());
        metadataRepository.saveBucket(bucket);

        return bucket;
    }

    @Override
    @BizMethod(name = "deleteBucket", module = "z-oss", description = "", operation = BizMethod.Operation.DELETE)
    public void deleteBucket(String name, Long userId) {
        OssBucket bucket = validateBucket(name, userId);

        // 物理层删除（Provider 内部会校验是否非空）
        OssProvider provider = providerManager.provider();
        try {
            provider.deleteBucket(name);
        } catch (IOException e) {
            log.error("Provider 删除桶失败 [provider={}]: {}", provider.getType(), e.getMessage());
            throw new BucketException("删除桶失败: " + e.getMessage());
        }

        // 硬删而不是逻辑删：物理目录已经没了，留一行 deleted=1 的记录只会
        // 把同名桶永久堵死（唯一键 uk_name_user 冲突，第二次删又会撞）。
        metadataRepository.deleteBucketById(bucket.getId());
    }

    @Override
    @BizMethod(name = "listUserBuckets", module = "z-oss", description = "", operation = BizMethod.Operation.QUERY)
    public List<OssBucket> listUserBuckets(Long userId) {
        return metadataRepository.listBuckets(userId);
    }

    @Override
    @BizMethod(name = "validateBucket", module = "z-oss", description = "", operation = BizMethod.Operation.ACTION)
    public OssBucket validateBucket(String name, Long userId) {
        OssBucket bucket = metadataRepository.findBucket(name, userId);
        if (bucket == null) {
            throw new BucketException("Bucket not found: " + name);
        }
        return bucket;
    }

    @Override
    @BizMethod(name = "updateBucket", module = "z-oss", description = "", operation = BizMethod.Operation.UPDATE)
    public OssBucket updateBucket(String name, Long userId, String acl, String region, String policy) {
        OssBucket bucket = validateBucket(name, userId);

        if (acl != null) {
            // 同步 Provider 端 ACL
            try {
                providerManager.provider().setBucketAcl(name, acl);
            } catch (Exception e) {
                log.error("Provider 设置 ACL 失败: {}", e.getMessage());
                throw new BucketException("设置 ACL 失败: " + e.getMessage());
            }
            bucket.setAcl(acl);
        }
        if (region != null) {
            bucket.setRegion(region);
        }
        if (policy != null) {
            bucket.setPolicy(policy);
        }

        metadataRepository.updateBucket(bucket);
        return bucket;
    }

    @Override
    @BizMethod(name = "getBucketStats", module = "z-oss", description = "", operation = BizMethod.Operation.QUERY)
    public Map<String, Object> getBucketStats(String name, Long userId) {
        OssBucket bucket = validateBucket(name, userId);
        Map<String, Object> stats = new HashMap<>();
        stats.put("bucketName", bucket.getName());
        stats.put("region", bucket.getRegion());
        stats.put("acl", bucket.getAcl());
        stats.put("createTime", bucket.getCreateTime());
        // 物理层是否存在
        try {
            stats.put("physicalExists", providerManager.provider().doesBucketExist(name));
            stats.put("activeProvider", providerManager.getActiveType());
        } catch (Exception e) {
            stats.put("physicalExists", false);
        }
        return stats;
    }

    private void validateBucketName(String name) {
        if (name == null || !name.matches("^[a-z0-9][a-z0-9-]{2,62}[a-z0-9]$")) {
            throw new BucketException("Invalid bucket name: " + name);
        }
    }
}
