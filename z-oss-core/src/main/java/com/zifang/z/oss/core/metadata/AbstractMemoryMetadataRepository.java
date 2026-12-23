package com.zifang.z.oss.core.metadata;

import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内存态元数据仓储基类：维护三张"表"的内存副本，并模拟 MySQL 实现的
 * 自增主键、时间戳填充与逻辑删除（deleted=1）语义。
 *
 * <p>文件后端 {@link FileMetadataRepository} 继承本类，在每次变更后把三张表整体写入 z-util-kv 的一个原子写批。
 */
public abstract class AbstractMemoryMetadataRepository implements OssMetadataRepository {

    protected final Map<Long, OssBucket> buckets = new LinkedHashMap<>();
    protected final Map<Long, OssObject> objects = new LinkedHashMap<>();
    protected final Map<Long, OssUser> users = new LinkedHashMap<>();
    protected long sequence = 0L;

    /** 变更钩子：文件后端在这里落盘。 */
    protected void changed() {
    }

    private static boolean active(Integer deleted) {
        return deleted == null || deleted == 0;
    }

    protected long nextId() {
        return ++sequence;
    }

    // ==================== 桶 ====================

    @Override
    public synchronized OssBucket findBucket(String name, Long userId) {
        for (OssBucket b : buckets.values()) {
            if (!active(b.getDeleted())) {
                continue;
            }
            if (eq(b.getName(), name) && eq(b.getUserId(), userId)) {
                return b;
            }
        }
        return null;
    }

    @Override
    public synchronized List<OssBucket> listBuckets(Long userId) {
        List<OssBucket> out = new ArrayList<>();
        for (OssBucket b : buckets.values()) {
            if (active(b.getDeleted()) && eq(b.getUserId(), userId)) {
                out.add(b);
            }
        }
        return out;
    }

    @Override
    public synchronized void saveBucket(OssBucket bucket) {
        LocalDateTime now = LocalDateTime.now();
        if (bucket.getId() == null) {
            bucket.setId(nextId());
        } else {
            sequence = Math.max(sequence, bucket.getId());
        }
        if (bucket.getCreateTime() == null) {
            bucket.setCreateTime(now);
        }
        if (bucket.getUpdateTime() == null) {
            bucket.setUpdateTime(now);
        }
        if (bucket.getDeleted() == null) {
            bucket.setDeleted(0);
        }
        buckets.put(bucket.getId(), bucket);
        changed();
    }

    @Override
    public synchronized void updateBucket(OssBucket bucket) {
        if (bucket.getId() == null) {
            throw new IllegalArgumentException("updateBucket 需要 id");
        }
        bucket.setUpdateTime(LocalDateTime.now());
        buckets.put(bucket.getId(), bucket);
        changed();
    }

    @Override
    public synchronized void deleteBucketById(Long id) {
        if (id == null) {
            return;
        }
        buckets.remove(id);
        changed();
    }

    // ==================== 对象 ====================

    @Override
    public synchronized OssObject findObject(String bucketName, String objectKey, Long userId) {
        for (OssObject o : objects.values()) {
            if (active(o.getDeleted())
                    && eq(o.getBucketName(), bucketName)
                    && eq(o.getObjectKey(), objectKey)
                    && eq(o.getUserId(), userId)) {
                return o;
            }
        }
        return null;
    }

    @Override
    public synchronized OssObject findObjectByKey(String bucketName, String objectKey) {
        for (OssObject o : objects.values()) {
            if (active(o.getDeleted())
                    && eq(o.getBucketName(), bucketName)
                    && eq(o.getObjectKey(), objectKey)) {
                return o;
            }
        }
        return null;
    }

    @Override
    public synchronized List<OssObject> listObjects(String bucketName, Long userId, String prefix) {
        List<OssObject> out = new ArrayList<>();
        for (OssObject o : objects.values()) {
            if (!active(o.getDeleted())) {
                continue;
            }
            if (!eq(o.getBucketName(), bucketName) || !eq(o.getUserId(), userId)) {
                continue;
            }
            if (prefix != null && !prefix.isEmpty()) {
                String key = o.getObjectKey();
                if (key == null || !key.startsWith(prefix)) {
                    continue;
                }
            }
            out.add(o);
        }
        out.sort(Comparator.comparing(OssObject::getObjectKey,
                Comparator.nullsFirst(Comparator.naturalOrder())));
        return out;
    }

    @Override
    public synchronized boolean hasObject(String bucketName, String objectKey, Long userId) {
        for (OssObject o : objects.values()) {
            if (active(o.getDeleted())
                    && eq(o.getBucketName(), bucketName)
                    && eq(o.getObjectKey(), objectKey)
                    && eq(o.getUserId(), userId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized void saveObject(OssObject object) {
        LocalDateTime now = LocalDateTime.now();
        if (object.getId() == null) {
            object.setId(nextId());
        } else {
            sequence = Math.max(sequence, object.getId());
        }
        if (object.getCreateTime() == null) {
            object.setCreateTime(now);
        }
        if (object.getUpdateTime() == null) {
            object.setUpdateTime(now);
        }
        if (object.getDeleted() == null) {
            object.setDeleted(0);
        }
        objects.put(object.getId(), object);
        changed();
    }

    @Override
    public synchronized void updateObject(OssObject object) {
        if (object.getId() == null) {
            throw new IllegalArgumentException("updateObject 需要 id");
        }
        object.setUpdateTime(LocalDateTime.now());
        objects.put(object.getId(), object);
        changed();
    }

    @Override
    public synchronized void deleteObjectById(Long id) {
        if (id == null) {
            return;
        }
        OssObject o = objects.get(id);
        if (o != null) {
            o.setDeleted(1);
            o.setUpdateTime(LocalDateTime.now());
            changed();
        }
    }

    @Override
    public synchronized void deleteObjects(String bucketName, String objectKey, Long userId) {
        boolean any = false;
        for (OssObject o : objects.values()) {
            if (active(o.getDeleted())
                    && eq(o.getBucketName(), bucketName)
                    && eq(o.getObjectKey(), objectKey)
                    && eq(o.getUserId(), userId)) {
                o.setDeleted(1);
                o.setUpdateTime(LocalDateTime.now());
                any = true;
            }
        }
        if (any) {
            changed();
        }
    }

    // ==================== 用户 ====================

    @Override
    public synchronized OssUser findUserByAccessKey(String accessKey) {
        for (OssUser u : users.values()) {
            if (active(u.getDeleted()) && eq(u.getAccessKey(), accessKey)) {
                return u;
            }
        }
        return null;
    }

    @Override
    public synchronized OssUser findUserByUsername(String username) {
        for (OssUser u : users.values()) {
            if (active(u.getDeleted()) && eq(u.getUsername(), username)) {
                return u;
            }
        }
        return null;
    }

    @Override
    public synchronized void saveUser(OssUser user) {
        LocalDateTime now = LocalDateTime.now();
        if (user.getId() == null) {
            user.setId(nextId());
        } else {
            sequence = Math.max(sequence, user.getId());
        }
        if (user.getCreateTime() == null) {
            user.setCreateTime(now);
        }
        if (user.getUpdateTime() == null) {
            user.setUpdateTime(now);
        }
        if (user.getDeleted() == null) {
            user.setDeleted(0);
        }
        users.put(user.getId(), user);
        changed();
    }

    @Override
    public synchronized void updateUser(OssUser user) {
        if (user.getId() == null) {
            throw new IllegalArgumentException("updateUser 需要 id");
        }
        user.setUpdateTime(LocalDateTime.now());
        users.put(user.getId(), user);
        changed();
    }

    protected static boolean eq(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }
}
