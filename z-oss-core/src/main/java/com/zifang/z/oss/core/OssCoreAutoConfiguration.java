package com.zifang.z.oss.core;

import com.zifang.z.oss.core.backup.BackupChainProperties;
import com.zifang.z.oss.core.backup.BackupChainService;
import com.zifang.z.oss.core.domain.mapper.OssBucketMapper;
import com.zifang.z.oss.core.domain.mapper.OssObjectMapper;
import com.zifang.z.oss.core.domain.mapper.OssUserMapper;
import com.zifang.z.oss.core.file.FileStorageService;
import com.zifang.z.oss.core.file.impl.FileStorageServiceImpl;
import com.zifang.z.oss.core.metadata.FileMetadataRepository;
import com.zifang.z.oss.core.metadata.InMemoryMetadataRepository;
import com.zifang.z.oss.core.metadata.MybatisMetadataRepository;
import com.zifang.z.oss.core.metadata.OssMetadataProperties;
import com.zifang.z.oss.core.metadata.OssMetadataRepository;
import com.zifang.z.oss.core.provider.OssProvider;
import com.zifang.z.oss.core.provider.OssProviderManager;
import com.zifang.z.oss.core.provider.impl.AliyunOssProperties;
import com.zifang.z.oss.core.provider.impl.AliyunOssProvider;
import com.zifang.z.oss.core.provider.impl.LocalOssProperties;
import com.zifang.z.oss.core.provider.impl.LocalOssProvider;
import com.zifang.z.oss.core.storage.FileStorageEngine;
import com.zifang.z.oss.core.storage.FileStorageProperties;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Z-OSS Core 自动配置（不包含 @MapperScan —— 由 web 模块的 OssModuleDataSource 负责，
 * 避免与 main-starter 多 SqlSessionFactory 场景冲突）
 * <p>
 * 同时通过 {@link ComponentScan} 注册以下子包内的 Spring 组件:
 * <ul>
 *   <li>{@code com.zifang.z.oss.core.domain.service.impl} — {@code @Service} 标注的 Oss*ServiceImpl</li>
 *   <li>{@code com.zifang.z.oss.core.init} — {@code @Component} 标注的 OssTenantInitializer</li>
 *   <li>{@code com.zifang.z.oss.core.provider.impl} — {@code @Component} 标注的 Provider 实现</li>
 * </ul>
 * 通过 {@code excludeFilters} 显式排除 {@code com.zifang.z.oss.core.domain.mapper.*} Mapper 接口,
 * 避免本组件扫描抢在 {@code OssModuleDataSource}{@code @MapperScan} 之前以默认 SqlSessionFactory 注册同名 mapper bean.
 */
@Configuration
@ComponentScan(
        basePackages = {
                "com.zifang.z.oss.core.domain.service.impl",
                "com.zifang.z.oss.core.init",
                "com.zifang.z.oss.core.provider.impl"
        },
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.REGEX,
                pattern = "com\\.zifang\\.z\\.oss\\.core\\.domain\\.mapper\\..*"
        )
)
@EnableConfigurationProperties({FileStorageProperties.class, AliyunOssProperties.class, LocalOssProperties.class,
        BackupChainProperties.class, OssMetadataProperties.class})
public class OssCoreAutoConfiguration {

    private static final Logger log = LogManager.getLogger(OssCoreAutoConfiguration.class);

    @Value("${oss.provider:local}")
    private String activeProviderType;

    // ==================== 底层存储引擎 ====================

    @Bean
    @ConditionalOnMissingBean
    public FileStorageEngine fileStorageEngine(FileStorageProperties props) {
        FileStorageEngine engine = new FileStorageEngine();
        engine.setRootPath(props.getRoot());
        log.info("FileStorageEngine 初始化完成: root={}", props.getRoot());
        return engine;
    }

    // ==================== 元数据仓储（MySQL / 本地文件 / 内存） ====================

    /**
     * 元数据仓储选择：
     * <ul>
     *   <li>显式 {@code oss.metadata.backend=mysql/file/memory} 按其指定；</li>
     *   <li>{@code auto}（默认）：MyBatis Mapper 可用（即有 DataSource + MapperScan）走 mysql，
     *       否则兜底 file 本地文件仓储 —— 保证无数据库时 local / s3 Provider 仍可独立工作。</li>
     * </ul>
     */
    @Bean
    @ConditionalOnMissingBean(OssMetadataRepository.class)
    public OssMetadataRepository ossMetadataRepository(
            OssMetadataProperties props,
            FileStorageProperties storageProps,
            ObjectProvider<OssBucketMapper> bucketMapperProvider,
            ObjectProvider<OssObjectMapper> objectMapperProvider,
            ObjectProvider<OssUserMapper> userMapperProvider) {
        String backend = props.getBackend() == null || props.getBackend().trim().isEmpty()
                ? "auto" : props.getBackend().trim().toLowerCase(Locale.ROOT);
        OssBucketMapper bucketMapper = bucketMapperProvider.getIfAvailable();
        OssObjectMapper objectMapper = objectMapperProvider.getIfAvailable();
        OssUserMapper userMapper = userMapperProvider.getIfAvailable();
        boolean mysqlMappersReady = bucketMapper != null && objectMapper != null && userMapper != null;

        if ("auto".equals(backend)) {
            backend = mysqlMappersReady ? "mysql" : "file";
        }
        OssMetadataRepository repository;
        switch (backend) {
            case "mysql":
                if (!mysqlMappersReady) {
                    throw new IllegalStateException(
                            "oss.metadata.backend=mysql 但当前上下文没有注册 OSS MyBatis Mapper"
                                    + "（请配置 DataSource + OssModuleDataSource 的 @MapperScan，"
                                    + "或改用 oss.metadata.backend=file/memory）");
                }
                repository = new MybatisMetadataRepository(bucketMapper, objectMapper, userMapper);
                break;
            case "file": {
                String root = props.getFileRoot();
                if (root == null || root.trim().isEmpty()) {
                    root = Paths.get(storageProps.getRoot() == null ? "/data/oss" : storageProps.getRoot(),
                            ".metadata").toString();
                }
                repository = new FileMetadataRepository(root);
                log.info("元数据后端: file (root={})", root);
                return repository;
            }
            case "memory":
                repository = new InMemoryMetadataRepository();
                break;
            default:
                throw new IllegalArgumentException("不支持的 oss.metadata.backend: " + props.getBackend()
                        + "（可选 auto/mysql/file/memory）");
        }
        log.info("元数据后端: {}", backend);
        return repository;
    }

    // ==================== Local Provider（默认） ====================

    @Bean
    @ConditionalOnMissingBean(name = "localOssProvider")
    @ConditionalOnProperty(name = "oss.provider", havingValue = "local", matchIfMissing = true)
    public OssProvider localOssProvider(FileStorageEngine engine, LocalOssProperties props) {
        if (props.getAccessKey() == null || props.getAccessKey().isEmpty()) {
            log.warn("oss.local.access-key 未配置, 预签名 URL 将使用内置默认密钥 —— 仅限本地开发");
        }
        log.info("注册 OssProvider: local");
        return new LocalOssProvider(engine, props.getAccessKey(), props.getPublicBaseUrl());
    }

    // ==================== Aliyun Provider ====================

    @Bean
    @ConditionalOnMissingBean(name = "aliyunOssProvider")
    @ConditionalOnProperty(name = "oss.provider", havingValue = "aliyun")
    public OssProvider aliyunOssProvider(AliyunOssProperties props) {
        log.info("注册 OssProvider: aliyun (endpoint={}, prefix={})",
                props.getEndpoint(), props.getBucketPrefix());
        return new AliyunOssProvider(props);
    }

    // ==================== Provider 门面 ====================

    @Bean
    @ConditionalOnMissingBean
    public OssProviderManager ossProviderManager(List<OssProvider> providers) {
        log.info("OssProviderManager 激活类型: {}，已注册: {}",
                activeProviderType,
                providers == null ? "[]" : providerTypes(providers));
        return new OssProviderManager(
                providers == null ? new ArrayList<>() : providers,
                activeProviderType);
    }

    // ==================== 备份链（滚动保留 N 份） ====================

    /**
     * 备份链 Bean：归档备份产物到对象存储，并按「保留最新 N 份」滚动淘汰。
     *
     * <p><b>默认不装配</b>（要 {@code oss.backup.enabled=true}）——
     * 备份链会删对象，没配 retention 就让它跑起来等于给了一把没上膛的枪。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "oss.backup.enabled", havingValue = "true")
    public BackupChainService backupChainService(OssProviderManager manager,
                                                  BackupChainProperties props) {
        log.info("备份链启用: bucket={}, keyPrefix={}, retention={}",
                props.getBucket(), props.getKeyPrefix(), props.getRetention());
        return new BackupChainService(manager.provider(), props);
    }

    // ==================== FileStorageService ====================

    @Bean(name = "fileStorageService")
    @ConditionalOnMissingBean(name = "fileStorageService")
    public FileStorageService fileStorageService(OssProviderManager manager,
                                                  FileStorageProperties props) {
        log.info("FileStorageService 初始化: bucket={}, publicBaseUrl={}",
                props.getDefaultBucket(), props.getPublicBaseUrl());
        return new FileStorageServiceImpl(manager, props);
    }

    private String providerTypes(List<OssProvider> providers) {
        List<String> types = new ArrayList<>();
        for (OssProvider p : providers) {
            types.add(p.getType());
        }
        return types.toString();
    }
}
