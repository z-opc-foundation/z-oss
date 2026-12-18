package com.zifang.z.oss.core.metadata;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;
import com.zifang.z.oss.core.domain.mapper.OssBucketMapper;
import com.zifang.z.oss.core.domain.mapper.OssObjectMapper;
import com.zifang.z.oss.core.domain.mapper.OssUserMapper;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 既有 MySQL + MyBatis-Plus 元数据实现（保持与历史行为一致，含逻辑删除与硬删桶）。
 */
public class MybatisMetadataRepository implements OssMetadataRepository {

    private final OssBucketMapper bucketMapper;
    private final OssObjectMapper objectMapper;
    private final OssUserMapper userMapper;

    public MybatisMetadataRepository(OssBucketMapper bucketMapper,
                                     OssObjectMapper objectMapper,
                                     OssUserMapper userMapper) {
        this.bucketMapper = bucketMapper;
        this.objectMapper = objectMapper;
        this.userMapper = userMapper;
    }

    @Override
    public String backend() {
        return "mysql";
    }

    // ==================== 桶 ====================

    @Override
    public OssBucket findBucket(String name, Long userId) {
        return bucketMapper.selectOne(new LambdaQueryWrapper<OssBucket>()
                .eq(OssBucket::getName, name)
                .eq(OssBucket::getUserId, userId));
    }

    @Override
    public List<OssBucket> listBuckets(Long userId) {
        return bucketMapper.selectList(new LambdaQueryWrapper<OssBucket>()
                .eq(OssBucket::getUserId, userId));
    }

    @Override
    public void saveBucket(OssBucket bucket) {
        LocalDateTime now = LocalDateTime.now();
        if (bucket.getCreateTime() == null) {
            bucket.setCreateTime(now);
        }
        if (bucket.getUpdateTime() == null) {
            bucket.setUpdateTime(now);
        }
        if (bucket.getDeleted() == null) {
            bucket.setDeleted(0);
        }
        bucketMapper.insert(bucket);
    }

    @Override
    public void updateBucket(OssBucket bucket) {
        bucket.setUpdateTime(LocalDateTime.now());
        bucketMapper.updateById(bucket);
    }

    @Override
    public void deleteBucketById(Long id) {
        bucketMapper.hardDeleteById(id);
    }

    // ==================== 对象 ====================

    @Override
    public OssObject findObject(String bucketName, String objectKey, Long userId) {
        return objectMapper.selectOne(new LambdaQueryWrapper<OssObject>()
                .eq(OssObject::getBucketName, bucketName)
                .eq(OssObject::getObjectKey, objectKey)
                .eq(OssObject::getUserId, userId));
    }

    @Override
    public OssObject findObjectByKey(String bucketName, String objectKey) {
        return objectMapper.selectOne(new LambdaQueryWrapper<OssObject>()
                .eq(OssObject::getBucketName, bucketName)
                .eq(OssObject::getObjectKey, objectKey));
    }

    @Override
    public List<OssObject> listObjects(String bucketName, Long userId, String prefix) {
        LambdaQueryWrapper<OssObject> wrapper = new LambdaQueryWrapper<OssObject>()
                .eq(OssObject::getBucketName, bucketName)
                .eq(OssObject::getUserId, userId);
        if (prefix != null && !prefix.isEmpty()) {
            wrapper.likeRight(OssObject::getObjectKey, prefix);
        }
        wrapper.orderByAsc(OssObject::getObjectKey);
        return objectMapper.selectList(wrapper);
    }

    @Override
    public boolean hasObject(String bucketName, String objectKey, Long userId) {
        Long count = objectMapper.selectCount(new LambdaQueryWrapper<OssObject>()
                .eq(OssObject::getBucketName, bucketName)
                .eq(OssObject::getObjectKey, objectKey)
                .eq(OssObject::getUserId, userId));
        return count != null && count > 0;
    }

    @Override
    public void saveObject(OssObject object) {
        LocalDateTime now = LocalDateTime.now();
        if (object.getCreateTime() == null) {
            object.setCreateTime(now);
        }
        if (object.getUpdateTime() == null) {
            object.setUpdateTime(now);
        }
        if (object.getDeleted() == null) {
            object.setDeleted(0);
        }
        objectMapper.insert(object);
    }

    @Override
    public void updateObject(OssObject object) {
        object.setUpdateTime(LocalDateTime.now());
        objectMapper.updateById(object);
    }

    @Override
    public void deleteObjectById(Long id) {
        if (id != null) {
            objectMapper.deleteById(id);
        }
    }

    @Override
    public void deleteObjects(String bucketName, String objectKey, Long userId) {
        objectMapper.delete(new LambdaQueryWrapper<OssObject>()
                .eq(OssObject::getBucketName, bucketName)
                .eq(OssObject::getObjectKey, objectKey)
                .eq(OssObject::getUserId, userId));
    }

    // ==================== 用户 ====================

    @Override
    public OssUser findUserByAccessKey(String accessKey) {
        return userMapper.selectOne(new LambdaQueryWrapper<OssUser>()
                .eq(OssUser::getAccessKey, accessKey));
    }

    @Override
    public OssUser findUserByUsername(String username) {
        return userMapper.selectOne(new LambdaQueryWrapper<OssUser>()
                .eq(OssUser::getUsername, username)
                .last("LIMIT 1"));
    }

    @Override
    public void saveUser(OssUser user) {
        LocalDateTime now = LocalDateTime.now();
        if (user.getCreateTime() == null) {
            user.setCreateTime(now);
        }
        if (user.getUpdateTime() == null) {
            user.setUpdateTime(now);
        }
        if (user.getDeleted() == null) {
            user.setDeleted(0);
        }
        userMapper.insert(user);
    }

    @Override
    public void updateUser(OssUser user) {
        user.setUpdateTime(LocalDateTime.now());
        userMapper.updateById(user);
    }
}
