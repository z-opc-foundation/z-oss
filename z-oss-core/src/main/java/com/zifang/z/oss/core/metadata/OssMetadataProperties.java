package com.zifang.z.oss.core.metadata;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对象元数据仓储配置。前缀 {@code oss.metadata}。
 *
 * <p>元数据（桶 / 对象 / 用户）不再只能落 MySQL：
 * <ul>
 *   <li>{@code auto}（默认）：检测到可用的 DataSource + MyBatis Mapper 时走 {@code mysql}，
 *       否则自动兜底到 {@code file}（无数据库也能独立使用 local / s3 Provider）；</li>
 *   <li>{@code mysql}：强制 MyBatis-Plus + MySQL（保持既有实现兼容）；</li>
 *   <li>{@code file}：本地 KV 仓储（z-util-kv，{@code <root>/metadata_kv/}），重启可恢复；</li>
 *   <li>{@code memory}：纯内存仓储，进程退出即丢，适合测试/临时场景。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "oss.metadata")
public class OssMetadataProperties {

    /**
     * 元数据后端：auto / mysql / file / memory。
     */
    private String backend = "auto";

    /**
     * 本地文件元数据仓储目录。为空时回退到 {@code ${oss.storage.file.root}/.metadata}
     * （即默认 {@code /data/oss/.metadata}）。
     */
    private String fileRoot = "";

    public String getBackend() {
        return backend;
    }

    public void setBackend(String backend) {
        this.backend = backend;
    }

    public String getFileRoot() {
        return fileRoot;
    }

    public void setFileRoot(String fileRoot) {
        this.fileRoot = fileRoot;
    }
}
