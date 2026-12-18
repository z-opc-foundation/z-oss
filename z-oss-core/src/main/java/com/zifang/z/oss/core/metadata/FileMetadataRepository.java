package com.zifang.z.oss.core.metadata;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地文件元数据仓储：整库以一份 JSON 快照落盘，进程重启时从同一文件恢复。
 *
 * <p>快照位于 {@code <root>/metadata.json}，每次写操作通过「写临时文件 + 原子改名」保证
 * 不会出现半截 JSON；目录自动创建。数据量按单机/测试场景设计，若需要高并发共享存储
 * 请切回 {@code mysql} 后端。
 */
public class FileMetadataRepository extends AbstractMemoryMetadataRepository {

    private final Path rootDir;
    private final Path snapshotFile;
    private final ObjectMapper om;

    public FileMetadataRepository(String root) {
        if (root == null || root.trim().isEmpty()) {
            throw new IllegalArgumentException("oss.metadata.file.root 不能为空");
        }
        this.rootDir = Paths.get(root.trim()).toAbsolutePath().normalize();
        this.snapshotFile = rootDir.resolve("metadata.json");
        this.om = new ObjectMapper();
        this.om.findAndRegisterModules();
        this.om.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        this.om.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        try {
            Files.createDirectories(rootDir);
        } catch (IOException e) {
            throw new IllegalStateException("创建元数据目录失败: " + rootDir, e);
        }
        load();
    }

    @Override
    public String backend() {
        return "file";
    }

    public Path getSnapshotFile() {
        return snapshotFile;
    }

    public Path getRootDir() {
        return rootDir;
    }

    @Override
    protected synchronized void changed() {
        persist();
    }

    private synchronized void load() {
        if (!Files.isRegularFile(snapshotFile)) {
            return;
        }
        try {
            Snapshot snap = om.readValue(Files.readAllBytes(snapshotFile), Snapshot.class);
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
        } catch (Exception e) {
            throw new IllegalStateException("加载元数据快照失败: " + snapshotFile + " (" + e.getMessage() + ")", e);
        }
    }

    private synchronized void persist() {
        Snapshot snap = new Snapshot();
        snap.sequence = sequence;
        snap.buckets = new ArrayList<>(buckets.values());
        snap.objects = new ArrayList<>(objects.values());
        snap.users = new ArrayList<>(users.values());
        Path tmp = null;
        try {
            Files.createDirectories(rootDir);
            tmp = Files.createTempFile(rootDir, "metadata-", ".tmp");
            om.writeValue(tmp.toFile(), snap);
            try {
                Files.move(tmp, snapshotFile, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, snapshotFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("写入元数据快照失败: " + snapshotFile + " (" + e.getMessage() + ")", e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** JSON 快照结构。 */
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
