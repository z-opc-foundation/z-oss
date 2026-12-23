package com.zifang.z.oss.core.metadata;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zifang.util.kv.Entry;
import com.zifang.util.kv.KvStore;
import com.zifang.util.kv.Options;
import com.zifang.util.kv.WriteBatch;
import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * 本地文件元数据仓储：元数据存放在 {@code <root>/metadata_kv}（z-util-kv），每次变更把
 * 桶 / 对象 / 用户三张表的当前快照整份写入一个 {@link WriteBatch}（WAL 原子帧），进程重启时
 * 从同一目录恢复。
 *
 * <p>旧版 {@code <root>/metadata.json} 快照在首次加载时一次性迁移进 KV，之后不再回读。
 * 数据量按单机/测试场景设计，若需要高并发共享存储请切回 {@code mysql} 后端。
 */
public class FileMetadataRepository extends AbstractMemoryMetadataRepository {

    private static final Logger log = LogManager.getLogger(FileMetadataRepository.class);

    /** KV 存储子目录名（相对元数据根目录）. */
    public static final String KV_DIR_NAME = "metadata_kv";

    private static final String LEGACY_FILE_NAME = "metadata.json";

    private static final String KEY_PREFIX = "meta/";
    private static final byte[] KEY_SEQUENCE = "meta/sequence".getBytes(StandardCharsets.UTF_8);
    private static final byte[] KEY_BUCKET_PREFIX = "meta/bucket/".getBytes(StandardCharsets.UTF_8);
    private static final byte[] KEY_OBJECT_PREFIX = "meta/object/".getBytes(StandardCharsets.UTF_8);
    private static final byte[] KEY_USER_PREFIX = "meta/user/".getBytes(StandardCharsets.UTF_8);
    private static final byte[] LEGACY_MARKER_KEY = "meta/legacy_imported".getBytes(StandardCharsets.UTF_8);

    private final Path rootDir;
    private final Path kvDir;
    private final Path legacyFile;
    private final ObjectMapper om;
    private KvStore store;

    public FileMetadataRepository(String root) {
        if (root == null || root.trim().isEmpty()) {
            throw new IllegalArgumentException("oss.metadata.file.root 不能为空");
        }
        this.rootDir = Paths.get(root.trim()).toAbsolutePath().normalize();
        this.kvDir = rootDir.resolve(KV_DIR_NAME);
        this.legacyFile = rootDir.resolve(LEGACY_FILE_NAME);
        this.om = new ObjectMapper();
        this.om.findAndRegisterModules();
        this.om.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        this.om.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        try {
            Files.createDirectories(rootDir);
        } catch (IOException e) {
            throw new IllegalStateException("创建元数据目录失败: " + rootDir, e);
        }
        open();
        load();
    }

    @Override
    public String backend() {
        return "file";
    }

    public Path getRootDir() {
        return rootDir;
    }

    public Path getKvDir() {
        return kvDir;
    }

    @Override
    protected synchronized void changed() {
        persist();
    }

    /** 释放 KV 存储（Spring 容器销毁时调用）.*/
    public synchronized void close() {
        if (store != null) {
            try {
                store.close();
            } finally {
                store = null;
            }
        }
    }

    private void open() {
        if (store != null) {
            return;
        }
        try {
            store = KvStore.open(kvDir, new Options().syncWrites(true));
        } catch (RuntimeException e) {
            throw new IllegalStateException("打开元数据 KV 失败: " + kvDir + " (" + e.getMessage() + ")", e);
        }
    }

    private synchronized void load() {
        try {
            long maxId = 0L;
            int scanned = 0;
            List<Entry> bucketEntries = store.scanPrefix(KEY_BUCKET_PREFIX, false, Integer.MAX_VALUE);
            scanned += bucketEntries.size();
            for (Entry e : bucketEntries) {
                OssBucket b = parse(e.value(), OssBucket.class);
                if (b != null && b.getId() != null) {
                    buckets.put(b.getId(), b);
                    maxId = Math.max(maxId, b.getId());
                }
            }
            List<Entry> objectEntries = store.scanPrefix(KEY_OBJECT_PREFIX, false, Integer.MAX_VALUE);
            scanned += objectEntries.size();
            for (Entry e : objectEntries) {
                OssObject o = parse(e.value(), OssObject.class);
                if (o != null && o.getId() != null) {
                    objects.put(o.getId(), o);
                    maxId = Math.max(maxId, o.getId());
                }
            }
            List<Entry> userEntries = store.scanPrefix(KEY_USER_PREFIX, false, Integer.MAX_VALUE);
            scanned += userEntries.size();
            for (Entry e : userEntries) {
                OssUser u = parse(e.value(), OssUser.class);
                if (u != null && u.getId() != null) {
                    users.put(u.getId(), u);
                    maxId = Math.max(maxId, u.getId());
                }
            }
            byte[] seqRaw = store.get(KEY_SEQUENCE);
            long seq = 0L;
            if (seqRaw != null) {
                try {
                    seq = Long.parseLong(new String(seqRaw, StandardCharsets.UTF_8));
                } catch (NumberFormatException ignore) {
                    // 跳过损坏的 sequence
                }
            }
            sequence = Math.max(seq, maxId);
            if (scanned == 0 && store.get(LEGACY_MARKER_KEY) == null && Files.isRegularFile(legacyFile)) {
                loadLegacySnapshot();
            }
        } catch (Exception e) {
            throw new IllegalStateException("加载元数据失败: " + kvDir + " (" + e.getMessage() + ")", e);
        }
    }

    private <T> T parse(byte[] raw, Class<T> type) {
        if (raw == null) {
            return null;
        }
        try {
            return om.readValue(raw, type);
        } catch (Exception ignore) {
            // 跳过损坏条目
            return null;
        }
    }

    private void loadLegacySnapshot() {
        try {
            Snapshot snap = om.readValue(Files.readAllBytes(legacyFile), Snapshot.class);
            buckets.clear();
            objects.clear();
            users.clear();
            long maxId = 0L;
            if (snap.buckets != null) {
                for (OssBucket b : snap.buckets) {
                    if (b != null && b.getId() != null) {
                        buckets.put(b.getId(), b);
                        maxId = Math.max(maxId, b.getId());
                    }
                }
            }
            if (snap.objects != null) {
                for (OssObject o : snap.objects) {
                    if (o != null && o.getId() != null) {
                        objects.put(o.getId(), o);
                        maxId = Math.max(maxId, o.getId());
                    }
                }
            }
            if (snap.users != null) {
                for (OssUser u : snap.users) {
                    if (u != null && u.getId() != null) {
                        users.put(u.getId(), u);
                        maxId = Math.max(maxId, u.getId());
                    }
                }
            }
            sequence = Math.max(snap.sequence, maxId);
            persistToKv(true);
            log.info("migrated metadata from legacy {} to {}", legacyFile, kvDir);
        } catch (Exception e) {
            throw new IllegalStateException("加载元数据快照失败: " + legacyFile + " (" + e.getMessage() + ")", e);
        }
    }

    private synchronized void persist() {
        persistToKv(false);
    }

    private synchronized void persistToKv(boolean withLegacyMarker) {
        if (store == null) {
            return;
        }
        try {
            WriteBatch batch = new WriteBatch();
            for (Entry e : store.scanPrefix(KEY_PREFIX.getBytes(StandardCharsets.UTF_8), false, Integer.MAX_VALUE)) {
                if (java.util.Arrays.equals(e.key(), LEGACY_MARKER_KEY)) {
                    continue;
                }
                batch.delete(e.key());
            }
            for (OssBucket b : buckets.values()) {
                batch.put(key(KEY_BUCKET_PREFIX, b.getId()), toJson(b));
            }
            for (OssObject o : objects.values()) {
                batch.put(key(KEY_OBJECT_PREFIX, o.getId()), toJson(o));
            }
            for (OssUser u : users.values()) {
                batch.put(key(KEY_USER_PREFIX, u.getId()), toJson(u));
            }
            batch.put(KEY_SEQUENCE, Long.toString(sequence).getBytes(StandardCharsets.UTF_8));
            if (withLegacyMarker) {
                batch.put(LEGACY_MARKER_KEY, new byte[]{'1'});
            }
            store.write(batch);
        } catch (Exception e) {
            throw new IllegalStateException("写入元数据失败: " + kvDir + " (" + e.getMessage() + ")", e);
        }
    }

    private static byte[] key(byte[] prefix, long id) {
        return (new String(prefix, StandardCharsets.UTF_8) + id).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] toJson(Object value) throws IOException {
        return om.writeValueAsBytes(value);
    }

    /** 旧版 JSON 快照结构（仅用于一次性迁移）. */
    public static class Snapshot {
        public long sequence;
        public List<OssBucket> buckets;
        public List<OssObject> objects;
        public List<OssUser> users;

        public long getSequence() {
            return sequence;
        }

        public void setSequence(long sequence) {
            this.sequence = sequence;
        }

        public List<OssBucket> getBuckets() {
            return buckets;
        }

        public void setBuckets(List<OssBucket> buckets) {
            this.buckets = buckets;
        }

        public List<OssObject> getObjects() {
            return objects;
        }

        public void setObjects(List<OssObject> objects) {
            this.objects = objects;
        }

        public List<OssUser> getUsers() {
            return users;
        }

        public void setUsers(List<OssUser> users) {
            this.users = users;
        }
    }
}
