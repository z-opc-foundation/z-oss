package com.zifang.z.oss.core.metadata;

import com.zifang.util.kv.KvStore;
import com.zifang.z.oss.core.domain.entity.OssBucket;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FileMetadataRepository 测试：KV 持久化往返 / 重启恢复 / 旧版 metadata.json 一次性迁移 / 坏条目跳过。
 */
class FileMetadataRepositoryTest {

    private static OssBucket bucket(String name, Long userId) {
        OssBucket b = new OssBucket();
        b.setName(name);
        b.setUserId(userId);
        b.setRegion("us-east-1");
        b.setAcl("private");
        return b;
    }

    private static OssObject object(String bucketName, String key, Long userId) {
        OssObject o = new OssObject();
        o.setBucketName(bucketName);
        o.setObjectKey(key);
        o.setObjectName(key);
        o.setContentType("text/plain");
        o.setContentLength(3L);
        o.setUserId(userId);
        return o;
    }

    private static OssUser user(String username, String accessKey) {
        OssUser u = new OssUser();
        u.setUsername(username);
        u.setAccessKey(accessKey);
        u.setSecretKey("sk");
        u.setStatus(1);
        return u;
    }

    @Test
    @DisplayName("保存桶/对象/用户后换实例重开: 三张表与自增序列都还在")
    void saveThenReopenRestoresBucketsObjectsUsersAndSequence(@TempDir Path tmp) {
        Path root = tmp.resolve("meta");
        FileMetadataRepository first = new FileMetadataRepository(root.toString());
        assertEquals("file", first.backend());

        first.saveBucket(bucket("b1", 100L));
        first.saveBucket(bucket("b2", 100L));
        first.saveObject(object("b1", "a/1.txt", 100L));
        first.saveUser(user("u1", "ak1"));
        long lastId = first.listBuckets(100L).size() + 1L;
        first.close();

        assertTrue(new File(first.getKvDir().toFile(), "CURRENT").isFile(), "KV 存储应已建立");

        FileMetadataRepository second = new FileMetadataRepository(root.toString());
        assertEquals(2, second.listBuckets(100L).size());
        assertNotNull(second.findBucket("b1", 100L));
        assertNotNull(second.findObjectByKey("b1", "a/1.txt"));
        assertNotNull(second.findUserByAccessKey("ak1"));
        assertEquals("sk", second.findUserByUsername("u1").getSecretKey());

        // 自增序列必须从上次的最大 id 继续，不能从 1 重新发号
        OssBucket next = bucket("b3", 100L);
        second.saveBucket(next);
        assertTrue(next.getId() > lastId, "重启后新 id 不应与旧 id 冲突, got=" + next.getId());
        second.close();
    }

    @Test
    @DisplayName("旧版 metadata.json 首次打开迁移进 KV；之后即使旧文件还在也不会把已删数据带回来")
    void legacyMetadataJsonMigratesOnceAndNeverResurrectsDeletedRows(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("meta");
        Files.createDirectories(root);
        String legacy = "{\"sequence\":10,"
                + "\"buckets\":[{\"id\":1,\"name\":\"b1\",\"userId\":100,\"deleted\":0}],"
                + "\"objects\":[{\"id\":2,\"bucketId\":1,\"bucketName\":\"b1\",\"objectKey\":\"a.txt\",\"userId\":100,\"deleted\":0}],"
                + "\"users\":[{\"id\":3,\"username\":\"u1\",\"accessKey\":\"ak\",\"secretKey\":\"sk\",\"status\":1,\"deleted\":0}]}";
        Path legacyFile = root.resolve("metadata.json");
        Files.write(legacyFile, legacy.getBytes(StandardCharsets.UTF_8));

        FileMetadataRepository migrated = new FileMetadataRepository(root.toString());
        assertNotNull(migrated.findBucket("b1", 100L));
        assertNotNull(migrated.findObjectByKey("b1", "a.txt"));
        assertNotNull(migrated.findUserByAccessKey("ak"));
        // 迁移后 sequence=10，新 id 必须从 11 开始
        OssBucket fresh = bucket("b-new", 100L);
        migrated.saveBucket(fresh);
        assertEquals(11L, fresh.getId());
        // 物理删除迁移来的桶
        migrated.deleteBucketById(1L);
        migrated.close();

        // 旧文件保留在盘上：重开后不能再次被迁移回来
        assertTrue(Files.exists(legacyFile));
        FileMetadataRepository reboot = new FileMetadataRepository(root.toString());
        assertNull(reboot.findBucket("b1", 100L), "已删除的旧数据不能被旧快照复活");
        assertNotNull(reboot.findBucket("b-new", 100L));
        reboot.close();
    }

    @Test
    @DisplayName("KV 里一条坏值只丢那一条，其余照读")
    void damagedEntryIsSkippedWithoutLosingNeighbours(@TempDir Path tmp) {
        Path root = tmp.resolve("meta");
        FileMetadataRepository first = new FileMetadataRepository(root.toString());
        first.saveBucket(bucket("good1", 100L));
        first.saveBucket(bucket("good2", 100L));
        Path kvDir = first.getKvDir();
        first.close();

        KvStore raw = KvStore.open(kvDir);
        try {
            raw.put("meta/bucket/999", "{\"id\":999,\"name\":\"Broken\"");
        } finally {
            raw.close();
        }

        FileMetadataRepository reboot = new FileMetadataRepository(root.toString());
        assertEquals(2, reboot.listBuckets(100L).size());
        assertNotNull(reboot.findBucket("good1", 100L));
        assertNotNull(reboot.findBucket("good2", 100L));
        assertNull(reboot.findBucket("Broken", 100L));
        reboot.close();
    }

    @Test
    @DisplayName("非法 root 抛 IllegalArgumentException；嵌套目录自动创建")
    void validatesRootAndCreatesNestedDirectories(@TempDir Path tmp) {
        assertThrows(IllegalArgumentException.class, () -> new FileMetadataRepository(" "));
        assertThrows(IllegalArgumentException.class, () -> new FileMetadataRepository(null));

        Path nested = tmp.resolve("a/b/c");
        FileMetadataRepository repo = new FileMetadataRepository(nested.toString());
        assertTrue(Files.isDirectory(nested));
        repo.saveBucket(bucket("x", 1L));
        assertTrue(Files.isDirectory(repo.getKvDir()));
        repo.close();

        File dir = nested.toFile();
        String[] tmps = dir.list((parent, name) -> name.endsWith(".tmp"));
        assertNotNull(tmps);
        assertEquals(0, tmps.length, "落盘后目录里不应留 .tmp: " + java.util.Arrays.toString(tmps));
    }
}
