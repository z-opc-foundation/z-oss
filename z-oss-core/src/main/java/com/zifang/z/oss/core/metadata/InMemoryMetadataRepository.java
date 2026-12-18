package com.zifang.z.oss.core.metadata;

/**
 * 纯内存元数据仓储：进程退出即丢，适合测试与无持久化要求的临时场景。
 */
public class InMemoryMetadataRepository extends AbstractMemoryMetadataRepository {

    @Override
    public String backend() {
        return "memory";
    }
}
