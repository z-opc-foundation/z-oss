package com.zifang.z.oss.core.metadata;

import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;

import java.util.List;

/**
 * 对象存储元数据仓储 SPI。
 *
 * <p>把桶 / 对象 / 用户的元数据读写从 MyBatis-Plus 业务实现中抽出来，业务 Service 只依赖本接口。
 * 现有 MyBatis-Plus/MySQL 实现保留为 {@code mysql} 后端，另提供本地文件（{@code file}）
 * 与内存（{@code memory}）实现，便于无 DataSource 时独立运行 local / s3 Provider。
 */
public interface OssMetadataRepository {

    /** 后端标识：mysql / file / memory。 */
    String backend();

    // ==================== 桶 ====================

    OssBucket findBucket(String name, Long userId);

    List<OssBucket> listBuckets(Long userId);

    void saveBucket(OssBucket bucket);

    void updateBucket(OssBucket bucket);

    /** 物理删除桶元数据（绕过逻辑删除，对应原 Mapper#hardDeleteById）。 */
    void deleteBucketById(Long id);

    // ==================== 对象 ====================

    OssObject findObject(String bucketName, String objectKey, Long userId);

    OssObject findObjectByKey(String bucketName, String objectKey);

    List<OssObject> listObjects(String bucketName, Long userId, String prefix);

    boolean hasObject(String bucketName, String objectKey, Long userId);

    void saveObject(OssObject object);

    void updateObject(OssObject object);

    /** 按 id 逻辑删除对象（原 removeById 语义）。 */
    void deleteObjectById(Long id);

    /** 按 (bucketName, objectKey, userId) 逻辑删除该对象所有匹配行。 */
    void deleteObjects(String bucketName, String objectKey, Long userId);

    // ==================== 用户 ====================

    OssUser findUserByAccessKey(String accessKey);

    OssUser findUserByUsername(String username);

    void saveUser(OssUser user);

    void updateUser(OssUser user);
}
