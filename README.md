# z-oss

> 对象存储服务 —— z-oss 自己既是一个可插拔的对象存储后端（`local` 自持后端，对标 MinIO standalone），
> 也是一个多平台对接层（`aliyun` / `s3`，后者覆盖 AWS S3 与自建 MinIO）。
> 消费方只需依赖 `z-oss-spring-boot-starter` 一件，注入 `OssTemplate` 即可用对象/桶/分片全能力。

它解决的是两件事：一是"业务侧不想认识具体云厂商"——附件、头像、导入导出文件过去各处直连 SDK，
换环境就要改代码；二是"不想为了存附件再运维一套 MinIO"——`local` 后端自带存储引擎、流式落盘、
分片上传与签名 URL，不接任何外部平台也能独立提供对象存储服务。

## 模块

| 模块 | 定位 |
|------|------|
| `z-oss-common` | 纯 enum / exception，无 Spring 依赖 |
| `z-oss-core` | `OssProvider` SPI、存储引擎、各后端实现、领域服务 |
| `z-oss-spring-boot-starter` | **消费方入口**：自动装配 + `OssTemplate` 门面 + S3/MinIO 平台对接 |
| `z-oss-api` | 可独立运行的 REST 服务（Bucket/Object/用户/鉴权） |

`OssProviderManager` 按 `oss.provider` 配置项挑出当前激活实现；对象元数据（桶、对象、用户）落 MySQL，
字节流落 provider。业务方既可以只引 `z-oss-common` 拿枚举与异常，也可以把 `z-oss-api` 当独立服务
（`ZOssApplication`）或当可嵌入的自动装配模块（`OssWebAutoConfiguration` + `spring.factories`）使用。

---

## 📋 基本信息

| 字段 | 值 |
|------|-----|
| **仓库** | `z-oss`（对象存储服务） |
| **Maven 坐标** | `io.github.yuku123:z-oss` · `z-oss-common` · `z-oss-core` · `z-oss-api` |
| **当前版本** | `1.0.6`（根 POM 用的是普通 `<version>`，**不是** `<revision>` + CI-friendly，子模块 `<parent>` 里写死 `1.0.6`） |
| **父项目** | `io.github.yuku123:z-boot-parent:1.2.4`（`<relativePath/>` 留空，parent 在 repo1 不在磁盘；第三方地板与兄弟仓权威表均已并入 parent 自身） |
| **Maven Central** | 已发布（2026-09-30 ranged GET `-r 0-0` 实测，均 **206**）：`z-oss-1.0.4.pom`、`z-oss-common-1.0.4.pom`、`z-oss-core-1.0.4.pom`、`z-oss-api-1.0.4.pom`、`z-oss-api-1.0.4-exec.jar`。`maven-metadata.xml` 上四个坐标的历史版本为 `1.0.1`（根/common）、`1.0.2`–`1.0.4`（core/api） |
| **默认端口** | `8082`（`z-oss-api/src/main/resources/z-oss-standalone.yml` 的 `server.port`（**刻意不叫** `application.yml`，见 `_doc/001_arch/02_库件配置约束.md`）；**未配置** `server.servlet.context-path`，所以没有 `/oss` 之类前缀） |
| **运行口径** | Java 17（`java.version=17` 由 parent 下发）· Spring Boot 3.3.13 · 日志实现 Log4j2 `2.17.2`（本仓按坐标逐条压回，刻意不与地板的 2.25.4 同值） |
| **最近更新** | 2026-09-30 |

> 消费方注意：fleet 里 `z-oss` 那一格当前面值也是 `1.0.4`，与 HEAD 同值；根 POM 的
> `dependencyManagement` 把自家 4 个坐标钉成 `${project.version}`，所以抬根版本时不会把旧版
> `z-oss-core` 字节码打进 `z-oss-api` 的包里。

---

## 🎯 能力清单

每一条都能对应到本仓的一个类或一个端点，写不出实现的一律不列（见文末「尚未实现」）。

| 能力 | 实现位置 | 说明 |
|------|----------|------|
| Provider 抽象与切换 | `z-oss-core` `provider/OssProvider` + `provider/OssProviderManager` | `OssProviderManager#provider()` 按 `oss.provider` 取激活实现，取不到抛 `IllegalStateException` 并列出已注册类型 |
| 本地文件系统后端 | `provider/impl/LocalOssProvider`（`getType()` 返回 `local`）+ `storage/FileStorageEngine` | 默认后端（`@ConditionalOnProperty(name="oss.provider", havingValue="local", matchIfMissing=true)`），落到 `oss.storage.file.root` 目录 |
| 阿里云 OSS 后端 | `provider/impl/AliyunOssProvider` + `AliyunOssProperties`（`getType()` 返回 `aliyun`） | 走 `aliyun-sdk-oss` 的 `OSSClientBuilder`；`bucket-prefix` 由 `resolveBucketName` 统一加前缀，签名 URL 由 SDK 生成 |
| 桶 CRUD / ACL / Policy | `api/controller/BucketController` → `IOssBucketService` / `OssBucketServiceImpl` | 创建、删除、列表与详情、更新（acl/region/policy）、ACL 读写、Policy 读写删、HEAD 存在性校验 |
| 对象上传 / 下载 / 删除 / 列表 | `api/controller/ObjectController` → `IOssObjectService` / `OssObjectServiceImpl` | `uploadObject` / `downloadObject` / `deleteObject` / `getObject` / `listObjects`（支持 `prefix`） |
| 对象复制 · 批量删除 · 建目录 | `ObjectController` `POST /object/copy`、`POST /object/batch-delete`、`POST /folder` | 目录即 `is_folder=1` 的零字节对象（`createFolder`） |
| 预签名下载 URL | `GET /object/url`（默认 `expires=3600` 秒）签发，`GET /object/download` 校验并直出字节 | Aliyun 返回 SDK 真实签名地址；Local 走 `ZOssSignature` 自己的 HMAC-SHA256 签名（`oss.local.access-key`），校验失败/过期一律 401 语义 |
| S3 协议后端（AWS S3 / MinIO / Ceph RGW） | `spring/provider/S3OssProvider` + `S3OssProperties`（`getType()` 返回 `s3`），在 **starter** 件内 | 同一套 S3 协议覆盖 AWS 与自建 MinIO，差别只在 `endpoint` 与 `path-style`；用 `io.minio:minio` 而非 aws-sdk，避免把 jackson/okhttp 家族拖进消费方依赖树 |
| 消费方门面 | `spring/template/OssTemplate`（在 **starter** 件内） | 注入一个 bean 覆盖对象/桶/分片全能力；无状态，业务代码不感知当前后端 |
| starter 自动装配 | `z-oss-spring-boot-starter` + `AutoConfiguration.imports` 与 `spring.factories` 双注册 | 消费方只依赖 starter 一件。各后端 bean 各自 `@ConditionalOnProperty`，配了谁才实例化谁；`oss.enabled=false` 整体关停 |
| 分片上传 | `OssProvider` 的 `initiate/uploadPart/complete/abort` 四方法（默认实现明确报"不支持"），Local 后端原生支持；端点 `POST /object/multipart/{init,part,complete,abort}` | 分片先落 `root/.zmultipart/<uploadId>/`，归并时按 partNumber 顺序流式拼进目标文件再原子改名，全程不把对象读进堆。**S3 后端不支持**（8.x 客户端没暴露 multipart 的高层 API） |
| 服务端复制 / 批量删除 / 范围读 | `OssProvider` 的 `copyObject` / `batchDeleteObjects` / `getObject(offset,length)` 默认实现；S3 后端走真协议（CopyObject / DeleteObjects / Range） | 同桶改名不下载再上传一遍 |
| 流式落盘与原子写 | `storage/FileStorageEngine#store` | 边读边算 MD5 边写临时文件再原子改名；原实现先 `ByteArrayOutputStream` 收全量，峰值堆 ≈ 文件大小 |
| 下载真二进制直出 | `ObjectController#downloadObject`（`StreamingResponseBody`）+ Range 支持 | 原实现返回 `Result.success(byte[])`，字节被 Jackson 序列化成 JSON，`Content-Type`/`Content-Length`/`ETag` set 在一个随即丢弃的 `HttpHeaders` 上 |
| 对象元数据（HEAD） | `HEAD /object/meta` | 返回 key / size / contentType / etag / lastModified，缺失时 404 |
| 桶统计 | `GET /bucket/stats` → `OssObjectServiceImpl#getBucketStats` | 键名实测为 `objectCount` / `totalSize` / `activeProvider` |
| 自有用户体系与 AK/SK | `api/controller/UserController` → `IOssUserService` / `OssUserServiceImpl` | 注册时生成 accessKey/secretKey，登录签发 `accessKey:secretKey` 形态的 token，另有改用户名、重置密钥、改密码 |
| Header 鉴权 | `api/config/AuthenticationInterceptor` | 只认 `X-Zoss-Access-Key` + `X-Zoss-Secret-Key` 两个请求头；缺头 401、SK 不匹配 401、`status != 1` 403；query 传密钥那条旁路已关闭 |
| 统一异常出口 | `api/config/OssGlobalExceptionHandler` + `z-oss-common/exception/*` | `OssException` 的 `code` 直接映射 HTTP 状态（`HttpStatus.valueOf`），其余异常收敛成 500 |
| 模块化数据源 | `api/config/OssModuleDataSource`（继承 z-boot `ModuleDataSourceTemplate`） | `z.base.db.oss.*` 缺省回退 `z.base.db.default.*`，产出 `dataSourceOss` + `sqlSessionFactoryOss`，Druid 连接保活由模板统一下发 |
| 自动装配 | `core/OssCoreAutoConfiguration`、`api/web/config/OssWebAutoConfiguration`（`META-INF/spring.factories`） | 后者被 main-starter 自动加载，并用 `excludeFilters` 排掉 demo 启动类 `ZOssApplication`，避免 `@MapperScan` 双通道抢注 mapper |
| 扩展点（SPI 缝） | `core/hook/OssTenantHook`、`BucketLifecycleHook`、`OssInitializer` | **本仓只有接口，0 个实现、0 处调用**；`OssCoreAutoConfiguration` 的 `@ComponentScan` 还列了一个并不存在的 `com.zifang.z.oss.core.init` 包 |

尚未实现（实测 0 命中，别按它接入）：阿里云之外的第二套云厂商对接（S3 协议后端已实现但仅本地分片
不支持，见下）、图片处理 pipeline、`deleteObjects`+`countDeleted`、CDN 与在线预览。
⚠ 分片上传的**过期巡检**没有实现：客户端开了分片又断线不调 abort 时，分片会一直占着
`oss.storage.file.root/.zmultipart`，需靠运维定期清。

---

## 🏗️ 项目结构

真实目录树（按本仓现状，不按规范理想形态描画）：

```
z-oss/
├── pom.xml                # 根聚合 POM：parent=z-boot-parent:1.2.4，<version>1.0.4</version>，4 个 module
├── z-oss-common/          # 纯 enum + exception，<dependencies> 为空（刻意不引 Spring）
├── z-oss-core/            # Provider 抽象 + domain(MyBatis-Plus 实体/Mapper/Service) + storage + hook
├── z-oss-api/             # REST 层 + 启动类 + 数据源装配 + z-oss-standalone.yml（**不叫** application* ⇒ 不劫持宿主；可独立跑，也可被 main-starter 引入）
├── _frontend/             # Vite + React 19 + antd 6 的 npm 工程；根 POM 的 <modules> 里该条已注释，不进 Maven reactor
├── _deploy/
│   └── Dockerfile         # ⚠ 部署资产在仓库根的 _deploy/，不在 _doc/002_deploy/（见「部署」一节）
├── sql/                   # 空目录，git 未跟踪任何文件；真正的 DDL 在 _doc/002_deploy/init/
├── _doc/                  # 001_arch（仅 00-overview.md）· 002_deploy/init（2 个 SQL）· 003_script（4 个脚本）· 004_skill（空）
└── LICENSE                # MIT
```

各模块职责（读源码得到，不是抄 POM 描述）：

- **`z-oss-common`** — `enums/BucketAcl`（4 值，code 为 `private` / `public-read` / `public-read-write` / `authenticated-read`）、
  `enums/ObjectStatus`（只有 `NORMAL(1)` / `DELETED(0)`）、`exception/OssException`（`getCode()`，默认 500）
  及其两个子类 `BucketException`、`ObjectException`。该 POM 的 `<dependencies>` 是空的。
- **`z-oss-core`** — `provider`（`OssProvider` 接口 + `OssProviderManager` 门面 + `Aliyun`/`Local` 两个实现）、
  `storage`（`StorageEngine` 接口、`FileStorageEngine` 本地实现、`FileStorageProperties`）、
  `domain`（`OssUser`/`OssBucket`/`OssObject`/`OssMultipart`/`OssPart` 实体、3 个 Mapper、3 组 Service 接口与实现）、
  `file`（`FileStorageService` 门面：`of(byte[])` + `getAllUrl(String)`，由 `FileStorageServiceImpl` 实现并注册成
  `fileStorageService` bean，**当前 REST 层没有调用它**，链路走的是 `IOssObjectService`）、`hook`。
- **前端产物落位** — `_frontend` 的构建产物只放 **`z-oss-api/src/main/resources/static/`**（`index.html` + `assets/`），
  被打包进 jar 后由 Spring Boot 在 `/` 直接对外提供。**`z-oss-core` 不再带任何 static**：
  2026-10-18 实测两处都在时，fat jar 里 `BOOT-INF/lib/z-oss-core.jar` 的 classpath 排在
  `BOOT-INF/classes` 前面，旧的前端会赢，控制台一直显示上一个版本的界面而完全无报错。
- **`z-oss-api`** — 6 个 Controller（40 个方法级映射，见 API 一节）、`AuthenticationInterceptor`、`WebMvcConfig`
  （只拦 `/api/v1/**`，放行 register/login）、`OssGlobalExceptionHandler`、`OssMybatisPlusConfig`、
  `OssModuleDataSource`、DTO/VO、`ZOssApplication`、`OssWebAutoConfiguration` + `spring.factories`。

> **纠偏**：`z-oss-core/pom.xml` 里那段"当前不在 aggregator 中（已临时排除）"的注释、
> 以及 `_doc/003_script/deploy_maven_center.sh` 头部同时写着 `✅ z-oss-core 已解耦` 和
> `⏸ z-oss-core 已排除` 的两行，都是历史残留。根 POM 的 `<modules>` 今天实实在在列了
> `z-oss-common`、`z-oss-core`、`z-oss-spring-boot-starter`、`z-oss-api` 四个模块；
> 其中 `z-oss-common`、`z-oss-core`、`z-oss-api` 三个坐标的 1.0.4 已实测可从 Central 回读
> （`z-oss-spring-boot-starter` 是消费方入口，不在本次回读范围内）。
> 四个模块的 POM 均未设置 `maven.deploy.skip`（全仓 `maven.deploy.skip` 只在根 POM 的一处**注释**里出现），
> 也就是说本仓没有 z-ctc 那种"演示模块永不发布"的例外。

---

## 🔧 技术栈

| 层级 | 技术 | 版本来源 |
|------|------|----------|
| 语言 / 运行时 | Java 17（`source`/`target` 8，非 `--release`；class major 61） | `z-boot-parent:1.2.4` 下发 |
| 框架 | Spring Boot 2.7.18 | 同上（`spring-boot.version` 由 parent 供，本仓只在 pluginManagement 保留 `${spring-boot.version}` 兜底） |
| 持久层 | MyBatis-Plus 3.5.7 + `mybatis-spring` 2.1.2（本仓按坐标写死压回，地板那一格是 2.0.6） | `z-boot-parent` 自带地板 + 根 POM |
| 连接池 | Druid 1.2.23（由 `z-boot-datasource-starter` 传递带入，本仓 `druid.version` 死键已删） | 地板 / starter |
| 数据库 | MySQL 8（`mysql-connector-j` 8.4.0，会连带 `protobuf-java` 3.25.5）；**没有 H2、没有 profile 化的内存库方案** | 地板 |
| 对象存储 SDK | `com.aliyun.oss:aliyun-sdk-oss` 3.17.4 | 地板 |
| 内部依赖 | `z-boot-web-starter` / `z-boot-datasource-starter` 1.0.19、`z-util-core` 1.0.14（`Result` / `ResultCode` 来自这里）、`z-util-kv` 1.2.22（file 后端元数据持久化：`<root>/metadata_kv/`，单条 `WriteBatch` 原子写批，旧版 `metadata.json` 首次加载自动迁移） | `z-boot-parent` 的兄弟仓权威表 / 根 POM DM |
| 日志 | Log4j2 2.17.2（`log4j-api`/`core`/`jul`/`slf4j-impl` 四条按坐标逐条压回）；代码里 12 处 `org.apache.logging.log4j`，0 处 slf4j/logback 直用 | 根 POM |
| 接口文档 | Knife4j `knife4j-openapi3-spring-boot-starter` 4.1.0（注意地板另有 `knife4j.version=3.0.3` 那一族，本仓用的是 openapi3 那一族） | 地板 |
| 前端 | React 19 + antd 6 + Vite 6 + react-router-dom 7，包名 `@zifang/z-oss-frontend`（`private: true`），另引 `@yuku123/z-oss-frontend-component`、`@yuku123/z-frontend-common` | `_frontend/package.json` |
| 构建 | Maven（flatten-maven-plugin 1.5.0，`flattenMode=oss` + `updatePomFile`，常开不挂 profile；发布形状是自包含 POM）· npm/pnpm（前端）· Docker（`_deploy/Dockerfile`） | 根 POM |

`_frontend/pom.xml` 里那个 `frontend-maven-plugin` 把 `dist/` 拷到
`z-oss-core/src/main/resources/static` 的链路，parent 还写着 `com.zifang:z-oss:1.0.0-SNAPSHOT`
（该坐标在本仓已不存在，且 `_frontend` 不在 `<modules>` 里），所以**这条链今天不会被 Maven 触发**；
静态产物得手工 `npm run build` 后再拷到 `z-oss-api/src/main/resources/static`。

---

## ⚙️ 配置项与后端切换

配置前缀是 `oss.*`（不是旧 README 写的 `z.oss.*`），由两个
`@ConfigurationProperties` 类承载：

| 配置键 | 定义处 | 默认值 | 说明 |
|--------|--------|--------|------|
| `oss.provider` | `OssCoreAutoConfiguration` 的 `@Value("${oss.provider:local}")` | `local` | 只接受 `local` / `aliyun` 两个值；写成别的值时 `OssProviderManager#provider()` 抛异常 |
| `oss.storage.file.root` | `FileStorageProperties#root` | `/data/oss` | 本地后端落盘根目录 |
| `oss.storage.file.default-bucket` | `FileStorageProperties#defaultBucket` | `z-team` | `FileStorageService` 用的默认桶 |
| `oss.storage.file.public-base-url` | `FileStorageProperties#publicBaseUrl` | `http://localhost:8888/oss-files/` | 拼公网 URL 用；⚠ 本仓**没有**注册 `/oss-files/**` 资源处理器，也没有把后端端口改成 8888，留默认值拼出来的地址当前不可达 |
| `oss.aliyun.endpoint` | `AliyunOssProperties#endpoint` | 无 | 如 `oss-cn-hangzhou.aliyuncs.com` |
| `oss.aliyun.access-key-id` / `access-key-secret` | `AliyunOssProperties` | 无 | 云厂商凭证，**见下面红线** |
| `oss.aliyun.security-token` | `AliyunOssProperties#securityToken` | 无 | 走 STS 时才填 |
| `oss.aliyun.bucket-prefix` | `AliyunOssProperties#bucketPrefix` | `""` | 给所有桶名加统一前缀，避免污染根账号 |
| `oss.aliyun.default-acl` | `AliyunOssProperties#defaultAcl` | `private` | 建桶默认 ACL |
| `server.port` | `z-oss-standalone.yml` | `8082` | 本仓只有这一份 yml，**没有 dev/prod 等 profile 文件**；由启动类用 `spring.config.additional-location` 显式加载 |
| `z.base.db.oss.*` → `z.base.db.default.*` | `ModuleDataSourceTemplate#buildDataSource` | host `localhost`、port `3306`、database `""` | 模块化数据源；`oss.*` 缺项时回退 `default.*` |
| `z.base.db.{oss,default}.initial-size` / `min-idle` / `max-active` / `max-wait` / `remove-abandoned` / `remove-abandoned-timeout` | 同上 | `5` / `5` / `20` / `60000` / `false` / `300` | Druid 池参数；连接保活（`testWhileIdle` + `keepAlive` + `SELECT 1`）是模板硬编码的，不可关 |
| `mybatis-plus.*` | `z-oss-standalone.yml` | 下划线转驼峰；逻辑删除字段 `deleted`，1/0 | |
| `spring.mvc.pathmatch.matching-strategy` | `z-oss-standalone.yml` | `ant_path_matcher` | |

**上传体积与分片**：全仓没有一处 `spring.servlet.multipart.*` 配置，也没有 `MultipartConfigElement` bean，
因此走 Spring Boot 2.7 的默认口径 —— 单个文件 1MB、整个请求 10MB；要放开必须在 yml 里显式写
`spring.servlet.multipart.max-file-size` / `max-request-size`（或用同名环境变量
`SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE` / `SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE`）。
另外 `FileStorageEngine#store` 是先把整个 `InputStream` 读进 `ByteArrayOutputStream` 再算 ETag、
再 `Files.write`，也就是说本地模式下**峰值堆占用 ≈ 文件大小**，放开 multipart 上限时要一并看 `-Xmx`。
应用层没有分片/断点续传实现（见「尚未实现」），大文件目前只能整传。

### 凭据红线

本仓接的是真实对象存储与真实 MySQL，README 只列**配置键名与环境变量名**，一律不复述任何 key id、
secret、桶名之外的口令值。

- `z-oss-standalone.yml`（`z-oss-api/src/main/resources/`）里的 MySQL 地址 / 账号 / 口令**一律走占位符**
  （`${SPRING_DATASOURCE_URL:…}` / `${SPRING_DATASOURCE_USERNAME:}` / `${SPRING_DATASOURCE_PASSWORD:}`，
  2026-10-19 起已脱敏），`z.base.db.default.*` 同理。
  ⇒ **任何真实值都不得被复制进文档、镜像层或日志**。
  ⚠ 该文件**刻意不叫** `application.yml`：库件把配置放 classpath 根会**劫持宿主**
  （Spring Boot 的 `classpath:/application.yml` 只解析到第一个命中）⇒ 约束与门禁见
  `_doc/001_arch/02_库件配置约束.md`。
- 可用的环境变量名（Spring Boot relaxed binding 覆盖同名配置键）：
  `SERVER_PORT`、`SPRING_APPLICATION_NAME`、
  `Z_BASE_DB_OSS_HOST` / `Z_BASE_DB_OSS_PORT` / `Z_BASE_DB_OSS_DATABASE` /
  `Z_BASE_DB_OSS_USERNAME` / `Z_BASE_DB_OSS_PASSWORD`，
  以及回退档 `Z_BASE_DB_DEFAULT_*`（含 `Z_BASE_DB_DEFAULT_HOST`）；
  `spring.datasource` 那份主数据源走 `SPRING_DATASOURCE_URL` / `SPRING_DATASOURCE_USERNAME` /
  `SPRING_DATASOURCE_PASSWORD`（2026-10-19 起 yml 里是占位符，部署必须注入前两个）；
  `OSS_PROVIDER`、`OSS_STORAGE_FILE_ROOT`、`OSS_ALIYUN_ENDPOINT`、
  `OSS_ALIYUN_ACCESS_KEY_ID`、`OSS_ALIYUN_ACCESS_KEY_SECRET`、`OSS_ALIYUN_SECURITY_TOKEN`、
  `OSS_ALIYUN_BUCKET_PREFIX`、`OSS_ALIYUN_DEFAULT_ACL`。
- 云厂商 AK/SK 与 STS token、数据库口令都必须由部署环境注入；`oss.aliyun.access-key-id` /
  `access-key-secret` 缺省时 `AliyunOssProvider` 构造 `OSSClient` 会在运行期失败，
  但 README 与代码注释都不该出现真值。
- 数据面鉴权凭证（z-oss 自己发给用户的 accessKey/secretKey）通过请求头
  `X-Zoss-Access-Key` / `X-Zoss-Secret-Key` 传输；`AuthenticationInterceptor` 明确拒绝 query 传参，
  原因就是 URL 会进访问日志。
- 发布侧凭证走 `_doc/003_script/*.sh`：`CENTRAL_USERNAME`、`CENTRAL_TOKEN`、`CENTRAL_GPG_PASSPHRASE`
  三个环境变量名由仓库根的 `.env` 提供（`.env` 已被 `.gitignore` 排除），
  `install-settings.sh` 往 `~/.m2/settings.xml` 写的也是 `${env.CENTRAL_USERNAME}` / `${env.CENTRAL_TOKEN}`
  占位符而非明文。

---

## 🚀 快速开始

### 编译

```bash
mvn clean install -DskipTests
```

第三方版本一律由 `z-boot-parent:1.2.4` 供给（第三方地板与兄弟仓权威表均已并入 parent 自身），
模块 POM 里不应再出现字面版本钉。构建报找不到版本时，先确认能解析到
`io.github.yuku123:z-boot-parent:1.2.4`（`relativePath` 留空，它在 repo1 不在磁盘）。
本仓没有 `.mvn/`、没有 `Makefile`、没有 `mvnw`。

### 本地跑起来

```bash
# 只改 provider，不动数据库口令的最小可用形态（仍需一个可达的 MySQL）
export OSS_PROVIDER=local
export OSS_STORAGE_FILE_ROOT=/tmp/z-oss-data
java -jar z-oss-api/target/z-oss-api-1.0.4-exec.jar
```

可执行 jar 的 classifier 是 `exec`（`spring-boot-maven-plugin` 配了 `<classifier>exec</classifier>`），
`z-oss-api/target/z-oss-api-1.0.4.jar` 那份是普通瘦 jar，可当依赖引用 —— 别把它当启动包。

服务起在 `http://localhost:8082`，无 context-path。Knife4j UI 在 `http://localhost:8082/doc.html`
（yml 未覆盖文档路径），Actuator 只因为引了 `spring-boot-starter-actuator` 而带默认 `/actuator/health`。
`_frontend` 构建产物被 `z-oss-core` 的 `static/` 打包，所以 `http://localhost:8082/` 直接就是管理台首页。

### 建库

DDL 只有 SQL 文件，没有 Flyway/Liquibase：
[`_doc/002_deploy/init/db.sql`](_doc/002_deploy/init/db.sql)（建 5 张表：`oss_user`、`oss_bucket`、
`oss_object`、`oss_part`、`oss_multipart`）与同目录的
[`_doc/002_deploy/init/oss.sql`](_doc/002_deploy/init/oss.sql)（同一套表结构的另一份写法，
含 AK/SK 列）。仓库根的 `sql/` 是空目录，不放东西。

### 前端

```bash
cd _frontend
npm install            # 或 pnpm install（pnpm-workspace.yaml 只设 nodeLinker: hoisted）
npm run dev            # vite，端口 3004
npm run build          # 产物在 _frontend/dist，需手工拷进 z-oss-api/src/main/resources/static
```

### 嵌入 main-starter（不独立起进程）

引入 `io.github.yuku123:z-oss-api`，`META-INF/spring.factories` 里的 `OssWebAutoConfiguration`
会自动生效，宿主应用**不必**在自己的 `@ComponentScan` 里列 `com.zifang.z.oss`。
两条硬约束写在 `OssWebAutoConfiguration` 的注释上，改这个类前先读它：
不要在它上面加 `@MapperScan`（mapper 注册由 `OssModuleDataSource` 独占），
也不要把扫描范围放宽到 `com.zifang.z.oss` 整包（会把 core 的 `@Mapper` 接口按默认
`SqlSessionFactory` 抢注，触发 "expected single matching bean but found 16"）。

---

## 🔌 API 一览

`z-oss-api` 下 **6 个 Controller、40 个方法级映射**：`/api/v1` 族 34 个
（`UserController` 6 / `BucketController` 10 / `ObjectController` 15 / `BackupController` 3）、`/api/oss-admin` 族 4 个（只读管理面）、
`/api/oss/*` 族 2 个（z-opc 侧的别名入口）。鉴权由 `AuthenticationInterceptor` 拦 `/api/v1/**`，
只放行 `POST /api/v1/user/register` 与 `POST /api/v1/user/login`。

> **路径口径纠偏**：`BucketController` 与 `ObjectController` 两个 Controller 的类级 Javadoc 还列着一批
> `/object/{bucketName}/{objectKey}`
> 这种 path-style 写法，但方法上的注解早已换成 query 参数风格 —— **下面这张表是按注解实测出来的，
> 是唯一可信的版本**。

用户（`UserController`，base `/api/v1/user`）：

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/v1/user/register` | 注册，免鉴权；返回 VO 里含生成的 accessKey / secretKey |
| POST | `/api/v1/user/login` | 登录，免鉴权；返回 `LoginResponseVO`，其 token 字段由 accessKey 与 secretKey 以冒号拼接 |
| GET | `/api/v1/user/info` | 当前用户信息（读 `X-Zoss-Access-Key`） |
| PUT | `/api/v1/user/info` | 改用户名 |
| POST | `/api/v1/user/reset-key` | 重置 accessKey / secretKey |
| POST | `/api/v1/user/password` | 改密码，请求体给 oldPassword / newPassword 两个字段 |

桶（`BucketController`，base `/api/v1/bucket`）：

| 方法 | 路径 | 关键入参 |
|------|------|----------|
| POST | `/api/v1/bucket` | body `CreateBucketRequest.name` |
| DELETE | `/api/v1/bucket` | `bucketName` |
| GET | `/api/v1/bucket` | `bucketName` 可选：不传 = 列表，传了 = 详情（两个裸 `@GetMapping` 会撞 Ambiguous mapping，已合并成一个入口） |
| PUT | `/api/v1/bucket` | `bucketName` + body acl/region/policy |
| GET · PUT | `/api/v1/bucket/acl` | `bucketName`（PUT body 给 `acl` 一个键） |
| GET · PUT · DELETE | `/api/v1/bucket/policy` | `bucketName`（PUT body 给 `policy` 一个键；DELETE 走 `updateBucket(..., null)` 清空） |
| HEAD | `/api/v1/bucket` | `bucketName`（存在性 + 归属校验） |
| GET | `/api/v1/bucket/stats` | `bucketName` —— 注意它挂在 `ObjectController`（base `/api/v1`）上，不在 `BucketController` 里 |

对象（`ObjectController`，base `/api/v1`）：

| 方法 | 路径 | 关键入参 |
|------|------|----------|
| POST | `/api/v1/object` | `bucketName` + `objectKey` + multipart 字段 `file`；无 Content-Type 时回落 `application/octet-stream` |
| GET | `/api/v1/object` | `bucketName` + `objectKey`；响应体是字节数组，但 `Content-Type`/`Content-Length`/`ETag` 只设在 `HttpHeaders` 对象上、随 `Result` 一起 JSON 化返回 —— 当前实现**不是**真正的二进制流下载 |
| GET | `/api/v1/object/download` | `bucketName` + `objectKey` + `expires` + `accessKeyId` + `signature`；返回 `StreamingResponseBody`，**这条才是真二进制流**（与上一条不同） |
| DELETE | `/api/v1/object` | `bucketName` + `objectKey` |
| GET | `/api/v1/object/list` | `bucketName` + 可选 `prefix` |
| POST | `/api/v1/folder` | `bucketName` + `folderKey` |
| HEAD | `/api/v1/object/meta` | `bucketName` + `objectKey`；不存在时 code 走 404 |
| POST | `/api/v1/object/copy` | `bucketName` + `objectKey` + body `destBucketName` / `destObjectKey` |
| POST | `/api/v1/object/batch-delete` | `bucketName` + body 为 key 字符串数组；部分失败不返回计数 |
| GET | `/api/v1/object/url` | `bucketName` + `objectKey` + `expires`（默认 3600 秒）；返回 `PresignedUrlVO`（url + expiresAt） |
| GET | `/api/v1/bucket/stats` | `bucketName`；返回 `objectCount` / `totalSize` / `activeProvider` |
| POST | `/api/v1/object/multipart/init` | `bucketName` + `objectKey` + 可选 `contentType`；返回 uploadId |
| POST | `/api/v1/object/multipart/part` | `bucketName` + `objectKey` + `uploadId` + `partNumber` + multipart 字段 `file` + 可选 `contentType` |
| POST | `/api/v1/object/multipart/complete` | `bucketName` + `objectKey` + `uploadId`；返回 `ObjectVO` |
| POST | `/api/v1/object/multipart/abort` | `bucketName` + `objectKey` + `uploadId`；丢弃已传分片 |

备份链（`BackupController`，base `/api/v1/backup`，TASK-20261012-027）：

| 方法 | 路径 | 关键入参 |
|------|------|----------|
| POST | `/api/v1/backup/archive` | multipart 字段 `file`（备份文件）+ 可选 `objectKey`；归档并执行滚动保留（保留最新 N 份） |
| GET | `/api/v1/backup/list` | 无 —— 当前保留的备份（最新在前） |
| GET | `/api/v1/backup/stats` | 无 —— 备份链计数（archives / archiveFailures / retentionDeletions / lastError） |

> 备份链**默认不启用**（要 `oss.backup.enabled=true`）：没启用时这三个端点返回 503，
> 而不是"看起来归档成功"。详见 `_doc/002_deploy/01-backup-chain.md`。

管理面（`OssAdminController`，base `/api/oss-admin`，**只读** —— 本文件只有 `@GetMapping`，没有任何写映射）：

| 方法 | 路径 | 关键入参 |
|------|------|----------|
| GET | `/api/oss-admin/whoami` | 无 —— 返回平台登录身份到 z-oss 账号的映射；`provisioned=false` 表示该账号在 z-oss 里没有身份（不降级成空列表冒充「有账号、桶为空」）；取不到 SSO 身份时返回 401 |
| GET | `/api/oss-admin/buckets` | 无 —— 桶列表（等价于 `GET /api/v1/bucket` 的 list 分支，但不需要 AK/SK） |
| GET | `/api/oss-admin/bucket/detail` | `name` —— 桶元数据 + 两份统计：`bucket_stats` 来自 `IOssBucketService`、`object_stats` 来自 `IOssObjectService`，两份不能只取一份 |
| GET | `/api/oss-admin/objects` | `name` + 可选 `prefix` —— 对象列表（`prefix` 原样交给 service，本层不拼接也不兜空） |

别名入口（`OssAliasController`，类在 `com.zifang.z.oss.host` 包下，**没有**类级前缀）：

| 方法 | 路径 | 关键入参 |
|------|------|----------|
| GET | `/api/oss/list` | 无 —— z-opc 侧 SSO 令牌直查桶列表 |
| GET | `/api/oss/{bucketName}` | path 变量 `bucketName` —— 桶详情 |

> ⚠ `/api/oss-admin/**` 与 `/api/oss/**` **不在** z-oss 自己的 `AuthenticationInterceptor` 口径里 ——
> 它们落在 z-opc 的 `/api/**` 整族上，由 **SSO 会话**（`SsoInterceptor`）鉴权，不是 AK/SK。
> （`OssAdminController` 类注释记录：实测 `/api/oss/list` 不带 token 一律 302。）

前端与后端的口径对不上，接之前要先修：`_frontend/src/services/api.js` 的 `bucketApi` / `objectApi`
仍在请求 path-style 的 `/bucket/{name}`、`/object/{bucket}/{key}`，这些路径在上表里一个都不存在；
`_frontend/vite.config.js` 的 `/api` 代理目标写的是 `http://localhost:8888`，而后端在 `8082`。
`_frontend/src/utils/request.js`（走 `@yuku123/z-frontend-common` 的那份）没有被任何页面 import，
5 个页面全部 import 的是 `services/api`。

---

## 🧪 测试

```bash
mvn test
```

仓内的测试类：`z-oss-core` 的 `LocalOssProviderMultipartTest`、`LocalOssProviderPathTest`、
`FileStorageEnginePrefixPruneTest`、`FileStorageEngineSecurityTest`，`z-oss-api` 的
`ObjectDownloadControllerTest`，`z-oss-spring-boot-starter` 的 `OssStarterAutoConfigurationTest`，
以及 `z-oss-core` 的 `ReadmeClaimsTest`（本 README 定量主张与源码重算值的对账守卫）；
`ZossDeployedServiceIT` 与 `S3OssProviderMinioIT` 打的是真实部署实例，不在 `mvn test` 的默认口径里。
旧 README 写的"单元测试 18 PASS"没有任何来源。也没有 `*PerformanceTest.java` 这类性能用例。

跨进程的行为验证仍然只能靠编译 + 手工冒烟：

```bash
mvn clean install -DskipTests                                  # 至少证明 reactor 与父链解析得通
# 起服务后用两个头跑一遍 register → login → bucket → object
curl -s -X POST 'http://localhost:8082/api/v1/bucket' \
  -H 'Content-Type: application/json' -H 'X-Zoss-Access-Key: <AK>' -H 'X-Zoss-Secret-Key: <SK>' \
  -d '{"name":"demo"}'
```

补测试时的已知坑：`z-boot-parent` 自带地板对 `spring-boot-starter-logging` 写了 `*:*` 通配 exclusion，
logback-classic / logback-core / log4j-to-slf4j 会从类路径静默消失。本仓生产实现一直是 Log4j2（不受影响），
但如果新增的测试用例直接用 logback，就得自己在 test scope 补依赖并在 POM 注释里写清原因。

---

## 🐳 部署

**镜像构建资产在仓库根的 [`_deploy/Dockerfile`](_deploy/Dockerfile)**，不在 [`_doc/002_deploy/`](_doc/002_deploy/)
（那一层现在只放 SQL）。这是本仓与组织文档收口规范不一致的地方之一，按现状记录如下：

```
仓库根/
├── _deploy/Dockerfile        # 唯一的 Dockerfile；_doc/002_deploy/ 下没有 Dockerfile
├── sql/                      # 空目录
└── _doc/002_deploy/init/     # 只有 db.sql + oss.sql
```

没有 `docker-compose*.yml`，没有 `k8s/`，没有 `Makefile`，[`_doc/002_deploy/`](_doc/002_deploy/) 里也没有部署说明文档。

`_deploy/Dockerfile` **当前不可直接用**，先修再跑，实测到三处问题：

1. 它 `COPY z-oss-api/target/z-oss-api-1.0.0-SNAPSHOT-exec.jar`，而 HEAD 版本是 `1.0.4`，
   产物名是 `z-oss-api-1.0.4-exec.jar` —— 文件名已对不上。
2. `EXPOSE 8088` 与 `HEALTHCHECK` 打的 `http://127.0.0.1:8088/doc.html`，跟 `z-oss-standalone.yml`
   的 `server.port: 8082` 是两个端口。
3. 这个文件里**串了两段 FROM 块**（`8-jre` 那份在前、`8-jdk` 那份在后，第二份还 `COPY ../z-oss-api/...`
   这种越出 build context 的路径）。Docker 只会按文件语义解析，结果是多余的一层 JDK 镜像定义被留在文件里。

能用的做法（build context 必须是仓库根，因为 COPY 路径以 `z-oss-api/...` 起头）：

```bash
mvn clean install -DskipTests
docker build -f _deploy/Dockerfile -t z-oss:1.0.4 .
docker run -d -p 8082:8082 \
  -e SERVER_PORT=8082 \
  -e OSS_PROVIDER=aliyun \
  -e OSS_ALIYUN_ENDPOINT=oss-cn-hangzhou.aliyuncs.com \
  -e OSS_ALIYUN_ACCESS_KEY_ID -e OSS_ALIYUN_ACCESS_KEY_SECRET \
  -e Z_BASE_DB_OSS_HOST -e Z_BASE_DB_OSS_DATABASE \
  -e Z_BASE_DB_OSS_USERNAME -e Z_BASE_DB_OSS_PASSWORD \
  -v /srv/oss-data:/data/oss \
  z-oss:1.0.4
```

（`OSS_ALIYUN_ACCESS_KEY_ID` 这类不带 `=` 的写法是把宿主环境透传进容器；不要把值写进命令行、
compose 文件或本文档。）

`_doc/003_script/build.sh` 那套"打包 → build → 起容器 → 健康检查 → 清理旧容器"的一键脚本还在，
但它的 `DOCKERFILE_PATH="./Dockerfile"`、`HOST_PORT/CONTAINER_PORT=8088`、`IMAGE_NAME=":latest"`
三项都与本仓现状不符（Dockerfile 在 `_deploy/`、端口 8082、镜像名空），要跑得先改这三行。
`_doc/003_script/package.sh` 就两句：`mvn clean` + `mvn install -DskipTests=true`。

---

## 📄 License

MIT，见仓库根 [`LICENSE`](LICENSE)（版权行 `Copyright (c) 2026 z-opc-foundation`），根 POM 的
`<licenses>` 同样声明 MIT License。旧 README 结尾那句"Internal use only. 版权属于 z-biz"与两者都不符，已删。

---

## 相关项目

| 项目 | 关系 |
|---|---|
| `z-boot` | 提供 `z-boot-parent`（自带第三方地板与兄弟仓权威表），以及本仓用到的 `z-boot-web-starter`、`z-boot-datasource-starter` |
| `z-util` | `z-util-core` 供给 `Result` / `ResultCode` 等返回体类型 |
| `z-ctc` | 4A 中心；本仓**不依赖** `z-ctc-core`（`OssTenantHook` 就是为此而留的反向缝），用户体系是 z-oss 自己的一套 |
| `z-boot-oss-starter` | 已发布到 Central（`1.0.19` ranged GET 实测 206），可作为对外聚合入口 |

---

## 文档目录

- [`_doc/008_troubleshooting/`](_doc/008_troubleshooting/) — 踩坑与失败要点（控制台三处契约断裂）
本项目文档统一收口在 `_doc/` 下（现状：`001_arch` 只有 1 篇、`004_skill` 是空目录）：

- [`_doc/001_arch/`](_doc/001_arch/) — 架构文档:
  - [`00-overview.md`](_doc/001_arch/00-overview.md) — 项目总览 / 模块关系 / 端口 / 技术栈 / 开发优先级
    （注意该文的口径比代码旧：它写的端口是 8094 与 8080、Spring Boot 2.7.12、MyBatis-Plus 3.3.1，
    实体名写作 `ZOssBucket` / `ZOssObject`，实测均与当前实现不符，以本文为准）
- [`_doc/002_deploy/`](_doc/002_deploy/) — 部署 SQL 与运维口径:
  - [`01-backup-chain.md`](_doc/002_deploy/01-backup-chain.md) — 备份归档与滚动保留策略
  - [`init/`](_doc/002_deploy/init/)
    - [`db.sql`](_doc/002_deploy/init/db.sql) — `oss_user` / `oss_bucket` / `oss_object` / `oss_part` / `oss_multipart` 建表
    - [`oss.sql`](_doc/002_deploy/init/oss.sql) — 同一套表结构的另一份写法
- [`_doc/003_script/`](_doc/003_script/) — 运维脚本:
  - [`build.sh`](_doc/003_script/build.sh) — 打包 + 镜像 + 容器 + 健康检查（端口/Dockerfile 路径需先修，见「部署」）
  - [`package.sh`](_doc/003_script/package.sh) — `mvn clean` + `mvn install -DskipTests=true`
  - [`deploy_maven_center.sh`](_doc/003_script/deploy_maven_center.sh) — `publish` / `verify` / `gpg-init` / `readme` / `help`，凭证从仓库根 `.env` 读
  - [`install-settings.sh`](_doc/003_script/install-settings.sh) — 往 `~/.m2/settings.xml` 注入 `server id="central"`（写 `${env.*}` 占位符，不落明文）
- `_doc/004_skill/` — AI skill 定义（目前为空目录，暂无 skill）

与规范不一致、但按现状如实记录的一处：Dockerfile 在仓库根 [`_deploy/`](_deploy/) 而不是
[`_doc/002_deploy/`](_doc/002_deploy/)。真正的 DDL 在 `_doc/002_deploy/init/`（`db.sql` / `oss.sql`）；
仓库根已无 `sql/` 目录（空目录 git 不跟踪，已清）。

_Maintained by the z-opc-foundation organization._

---

<!-- z-opc-foundation-sibling-registry:v1 -->
<!-- z-opc-foundation-sibling-registry:v1 -->
## 🔗 兄弟仓全景（z-opc-foundation 组织）

本仓隶属于 [z-opc-foundation](https://github.com/orgs/z-opc-foundation/repositories) 组织——一人公司基座的全部自研件（现存 93 仓，含私有仓；口径 2026-12-30 实读 lead 兄弟仓清单）。
> 产品成线后迁出本组织的仓（z-biz-erp / z-biz-rpa 迁入 [z-biz](https://github.com/orgs/z-biz) 组织）不在本清单内；已退役仓（z-agent-proxy / z-kb / z-ontology）迁至 [z-trash](https://github.com/z-trash) 组织 archived 只读。总清单权威持有处在 [z-opc-foundation-lead](https://github.com/z-opc-foundation/z-opc-foundation-lead) `008_组织规范/005_兄弟仓清单.md`。

| 仓 | 一句话说明 |
|---|---|
| [z-agent](https://github.com/z-opc-foundation/z-agent) | 云端 Agent 平台的库与 starter——ReAct/Plan 实现 + 注册中心 + REST 网关 + 只读控制面 |
| [z-agent-kernel](https://github.com/z-opc-foundation/z-agent-kernel) | Agent 框架基座——消息/工具/记忆/provider/会话 SPI + 轻量默认实现（纯 POJO 无 Spring） |
| [z-arthas](https://github.com/z-opc-foundation/z-arthas) | 纯 z-util 生态的 Java 在线诊断工具（对标 Arthas；原名 arthas，2026-12-24 正名）——attach 运行中 JVM，watch/trace/stack/monitor/tt/jad/dump/redefine/mc/ext；1.5.0 纯反射接入 z-jvm guest VM |
| [z-asset](https://github.com/z-opc-foundation/z-asset) | 企业资产台账——实物设备全生命周期 + 域名/证书/许可到期提醒 |
| [z-beat](https://github.com/z-opc-foundation/z-beat) | 轻量服务端日志采集代理（Z-BEAT）——按 z-observer 帧协议采集上报，配 z-observer / z-olap 消费 |
| [z-biz](https://github.com/z-opc-foundation/z-biz) | 商务外壳域——客户/合同/票据/对账四聚合 |
| [z-boot](https://github.com/z-opc-foundation/z-boot) | Spring Boot Starter 聚合仓 + 版本权威（火车制）——唯一消费入口 z-boot-parent |
| [z-bot](https://github.com/z-opc-foundation/z-bot) | 本地 agent 应用——终端 CLI + HTTP/SSE web 控制台 + 多通道 gateway（飞书/钉钉/webhook） |
| [z-cache](https://github.com/z-opc-foundation/z-cache) | RESP2 协议兼容的分布式内存缓存——Java 8 + Netty，Redis 客户端零修改直连 |
| [z-camuda](https://github.com/z-opc-foundation/z-camuda) | 【已退役·归档】基于 Camunda 的工作流封装层（原 z-wf 改名，与现行 z-wf 无共同历史） |
| [z-chaos](https://github.com/z-opc-foundation/z-chaos) | 纯 z-util 生态的 Java 混沌工程/故障注入工具（对标 ChaosBlade 的 JVM 方法级注入面）——attach 运行中 JVM，不改代码不重启，对指定类/方法注入延迟/异常/返回空值/比例抽样故障，destroy/reset 秒级回滚字节码 |
| [z-cognition](https://github.com/z-opc-foundation/z-cognition) | 业务认知域/认知舱——术语/概念/证据链 + memory/kb/ontology 渐进式模块 |
| [z-community](https://github.com/z-opc-foundation/z-community) | 社区线——技术社区/学习专栏/市场资源（自 z-team-org-community 独立成仓） |
| [z-config](https://github.com/z-opc-foundation/z-config) | 分布式配置中心 + 服务注册中心（类 Nacos）——Netty 长连接推送 + React 控制台 |
| [z-coord](https://github.com/z-opc-foundation/z-coord) | 分布式协调基础层（Raft 共识 + MVCC KV + Lease + Watch + Txn + 选主/锁/服务注册 recipe）——对标 etcd/ZooKeeper 内核，z-opcs/z-rpc 已依赖 |
| [z-crm](https://github.com/z-opc-foundation/z-crm) | 客户关系管理（CRM）——客户/联系人/商机/跟进/线索/合同/回款/任务/工单 9 表 + 总览统计，一个依赖拿到全套 `/api/crm/**` 与 `/z-crm/*` 前端面 |
| [z-ctc](https://github.com/z-opc-foundation/z-ctc) | 4A 中心——认证/授权/账户/审计，多租户 JWT + SSO 跨子域 |
| [z-db](https://github.com/z-opc-foundation/z-db) | 自研 Java 17 嵌入式关系型数据库——SQL/索引/事务/WAL+快照持久化 + JDBC 驱动 |
| [z-depot](https://github.com/z-opc-foundation/z-depot) | 自研制品仓库——Maven/npm/OCI 镜像与通用制品托管，替代外部 Nexus（2026-12-30 建仓并推送骨架） |
| [z-dms](https://github.com/z-opc-foundation/z-dms) | 数据源管控底座——统一登记、统一建池、统一探活、变更统一推送 |
| [z-docdb](https://github.com/z-opc-foundation/z-docdb) | 轻量嵌入式文档数据库（JSON 文档 + 过滤器 + 更新算子 + 二级索引 + 聚合）——存储引擎复用 z-util-kv，零第三方运行时依赖 |
| [z-env](https://github.com/z-opc-foundation/z-env) | 本地中间件与基础设施环境——31 个 docker-compose 场景 + make 一键运维 |
| [z-erp](https://github.com/z-opc-foundation/z-erp) | 进销存（ERP）全栈独立仓——物料/供应商/仓库/库存/采购/销售/退货/调拨/盘点 17 表 + 总览，出入库校验库存走事务回滚（⚠ 2026-11-18 旧 z-erp 迁入 z-biz 更名 z-biz-erp；本仓为 2026-12-19 同名重建新仓，与旧仓无共同历史） |
| [z-etl](https://github.com/z-opc-foundation/z-etl) | ETL 引擎——DataX 式线性作业 + Flink 式 DAG 流管道（键控状态/水位/窗口） |
| [z-ext](https://github.com/z-opc-foundation/z-ext) | Java 扩展点框架——@ExtPoint/@ExtImpl 运行期选实现，五档侵入方式 |
| [z-fms](https://github.com/z-opc-foundation/z-fms) | 新制造财务管理系统（FMS）——总账/凭证/科目/账簿/结账/应收应付/往来/资金/费用/成本/固定资产/工资/预算/发票税务/报表/分析/驾驶舱 16 域 + z-meta 元数据仓，`/api/fms/**` 与 `/z-fms/*` |
| [z-frontend-chart](https://github.com/z-opc-foundation/z-frontend-chart) | 平台共享图表包 @yuku123/z-frontend-chart——自研零依赖 Canvas 2D 引擎（16 类图型）+ ECharts 适配层 + ChartOption 契约（2026-12-19 自 z-frontend-render 隔离；0.3.0 图型大扩展） |
| [z-frontend-common](https://github.com/z-opc-foundation/z-frontend-common) | 全仓共享前端基座——AppLayout/LoginPage 等前端规范的唯一承载 |
| [z-frontend-markdown](https://github.com/z-opc-foundation/z-frontend-markdown) | Markdown 通用共享组件包（npm）——MarkdownLiveEditor/NoteMarkdown/MermaidBlock 单一真源 |
| [z-frontend-render](https://github.com/z-opc-foundation/z-frontend-render) | 平台共享前端渲染引擎——后端 schema 是唯一事实源，报表与低代码共用 |
| [z-graph](https://github.com/z-opc-foundation/z-graph) | 独立图数据库——MVCC 版本链存储 + OpenCypher 子集 + Bolt 风格协议 + React 控制台 |
| [z-gw](https://github.com/z-opc-foundation/z-gw) | 自研高性能 API 网关——Netty 手写运行时，Route/Predicate/Filter 模型可嵌 Spring Boot |
| [z-indexer](https://github.com/z-opc-foundation/z-indexer) | 【已抛弃·不克隆】代码索引服务——仓库注册表 + 定时重建索引 + 符号/调用链查询（CEO 2026-12-16 口径已抛弃，能力归 z-cognition 承接） |
| [z-introduce](https://github.com/z-opc-foundation/z-introduce) | 组织仓库展示站——全仓实测元数据汇总成可搜索静态站点 |
| [z-jvm](https://github.com/z-opc-foundation/z-jvm) | 用 Java 写的迷你 JVM——自研类加载 + 字节码解释器 + 宿主互操作；1.1.0 带 guest 诊断桥（可被 z-arthas attach 观测与热替换） |
| [z-kv](https://github.com/z-opc-foundation/z-kv) | 自研 Java 17 嵌入式有序 KV 引擎——LSM-Tree/WAL/SSTable/Bloom 过滤/快照/写批/分级压缩，零第三方运行时依赖（2026-12-30 建仓并推送；此前本地无 .git） |
| [z-laya](https://github.com/z-opc-foundation/z-laya) | 本地决策模型服务与语料/训练管理台——Jev 兼容的结构化判定（choice/score/noul 带概率），自养语料与模型（2026-12-30 建仓并推送；此前本地无 .git） |
| [z-lc](https://github.com/z-opc-foundation/z-lc) | 低代码平台——DB 驱动通用 CRUD 引擎 + 报表/模型设计框架 |
| [z-llm-agent](https://github.com/z-opc-foundation/z-llm-agent) | CLI Agent 服务化——把本机 CLI agent（CC/Hermes/Qoder 等）暴露成 OpenAI 兼容对话 API |
| [z-llm-gateway](https://github.com/z-opc-foundation/z-llm-gateway) | LLM 网关——OpenAI/Anthropic 双协议面 + 多 vendor 凭据池、限流与 token 记账 |
| [z-llm-msghub](https://github.com/z-opc-foundation/z-llm-msghub) | msgHub 中心消息路由——WebSocket 中心枢纽 + Agent 侧客户端 SDK |
| [z-mcp](https://github.com/z-opc-foundation/z-mcp) | MCP 服务端 + 上游聚合网关——Java 8 手写协议层，Spring Boot 自动装配 |
| [z-meta](https://github.com/z-opc-foundation/z-meta) | 元数据管理平台——租户/应用/接口清单登记 + @BizModel 业务模型采集 |
| [z-mill](https://github.com/z-opc-foundation/z-mill) | 资料磨坊——全格式文档转 Markdown/JSON/纯文本/HTML（对标 MinerU） |
| [z-mist](https://github.com/z-opc-foundation/z-mist) | KMS 分布式密钥/秘密管理平台——集中加密存储 + Netty 协议 + starter 嵌入 |
| [z-mq](https://github.com/z-opc-foundation/z-mq) | 自研分布式消息队列——NameServer+Broker+Store，形状对标 RocketMQ、自有 Netty 协议 |
| [z-msg](https://github.com/z-opc-foundation/z-msg) | 多通道消息 + WebSocket 实时下发基础设施——短信/邮件/站内信/Webhook/IM 平台 |
| [z-observer](https://github.com/z-opc-foundation/z-observer) | 可观测性域——指标/日志/链路 + 告警引擎 |
| [z-olap](https://github.com/z-opc-foundation/z-olap) | 自研 Java 17 嵌入式列式分析与日志数仓——时间分区/WAL/列式压缩段 + SQL 分析查询 + 保留与压缩 |
| [z-opc](https://github.com/z-opc-foundation/z-opc) | 一人公司统一后端+统一前端——单 JVM all-in-one 承载协作/Agent/RPA/交易/资产等业务域与自研中间件 |
| [z-opc-foundation-lead](https://github.com/z-opc-foundation/z-opc-foundation-lead) | 组织治理大脑——事实表、强制规范、跨仓工具集、新机器恢复钥匙（本清单权威持有处） |
| [z-opcs](https://github.com/z-opc-foundation/z-opcs) | 任务撮合/服务市场——用户付费发布诉求，持有者接单完成，金额自动瓜分 |
| [z-ops](https://github.com/z-opc-foundation/z-ops) | 个人公司运维平台——部署单元/镜像构建/WebShell/K8s 巡检 + Ops Agent 执行器 |
| [z-oss](https://github.com/z-opc-foundation/z-oss) | 对象存储服务——自持 local 后端 + aliyun/s3 对接层，starter 注入 OssTemplate **（本仓）** |
| [z-product](https://github.com/z-opc-foundation/z-product) | 产品设计信息汇总仓（开发域 PM 工件） |
| [z-qa](https://github.com/z-opc-foundation/z-qa) | 步骤式 API 链路测试平台——用例/计划/执行/报告/质量看板（对标 TestRail·MeterSphere） |
| [z-rpc](https://github.com/z-opc-foundation/z-rpc) | Java 8 + Netty RPC 框架——微内核 + SPI 插件化，形状参照 Dubbo/gRPC |
| [z-rtc](https://github.com/z-opc-foundation/z-rtc) | 生产级实时音视频基础层（WebRTC 信令 + SDP/ICE 协商 + SFU 房间转发 + 媒体轨道模型）——对标 LiveKit/Janus 传输面，JDK 17 + Netty，与 z-voice-demo（ASR/TTS 对话）分工不重叠 |
| [z-schedule](https://github.com/z-opc-foundation/z-schedule) | 分布式任务调度中枢（对标 XXL-Job）——选主 + 时间环排期，starter 嵌入宿主 |
| [z-script](https://github.com/z-opc-foundation/z-script) | 多 DSL 脚本平台 + Mock 平台——沙箱执行/版本灰度/可注册 MCP Tool，starter 内嵌 |
| [z-search](https://github.com/z-opc-foundation/z-search) | 自研 Java 17 全文检索与分析引擎——ES 风格 REST API + 控制台 |
| [z-security](https://github.com/z-opc-foundation/z-security) | 安全线缝合层（原名 z-biz-security，2026-12-15 正名）——场景化策略注册 + 四段流水线缝合与拦截判定 |
| [z-security-audit](https://github.com/z-opc-foundation/z-security-audit) | 审计与合规留痕（数据安全线留痕段）——事件模型 + 哈希链 + 事件出口 SPI + 留存期策略（原 z-audit，2026-12-21 核实 org 内已更名） |
| [z-security-baseline](https://github.com/z-opc-foundation/z-security-baseline) | 终端基线合规引擎（终端安全线预防面）——规则库 + 只读探针 + 判定 + 评分 + 报告 + CLI |
| [z-security-cloud](https://github.com/z-opc-foundation/z-security-cloud) | 云安全态势与权限治理工作台（安全线云原生面）——CSPM 配置检查 + CIEM 权限治理 + 暴露路径 |
| [z-security-compliance](https://github.com/z-opc-foundation/z-security-compliance) | 安全合规与治理工作台（安全线编排系统）——等保2.0/ISO27001 控制项 → 跨仓证据 → 四态评估 + 差距分析 |
| [z-security-detect](https://github.com/z-opc-foundation/z-security-detect) | 端点检测引擎（终端安全线判别面）——规则库 + 条件求值 + 窗口阈值 + 告警抑制 |
| [z-security-forensics](https://github.com/z-opc-foundation/z-security-forensics) | 终端取证引擎（终端安全线复盘面）——证据链 + 时间线 + 可核验取证包 |
| [z-security-llm](https://github.com/z-opc-foundation/z-security-llm) | LLM 应用安全守卫与评测工作台（安全线 AI 攻击面）——四点位护栏 + 工具分级策略 + 红队评测 |
| [z-security-mask](https://github.com/z-opc-foundation/z-security-mask) | 脱敏与遮蔽引擎（数据安全线脱敏段）——按敏感命中位置遮蔽，策略即数据（原 z-mask，2026-12-21 核实已更名） |
| [z-security-network](https://github.com/z-opc-foundation/z-security-network) | 网络安全策略审计台（安全线网络面）——规则表审计 + 遮蔽/冗余 + 推断暴露面 + 分段合规 |
| [z-security-redteam](https://github.com/z-opc-foundation/z-security-redteam) | 紫队与检测覆盖度工作台（安全线红队侧）——威胁画像 + 假设 + 覆盖度 + 检测工程待办 |
| [z-security-response](https://github.com/z-opc-foundation/z-security-response) | 响应处置引擎（终端安全线动手面）——剧本 + 审批闸 + 执行器 + 回滚 |
| [z-security-secret](https://github.com/z-opc-foundation/z-security-secret) | 凭据泄露检测台（安全线 secret 扫描面）——规则 + 掩码指纹 + 白名单 + 准入闸（不存原文不验活） |
| [z-security-sense](https://github.com/z-opc-foundation/z-security-sense) | 敏感识别与分类分级引擎（数据安全线底座）——规则目录 + 可插拔识别器 + 分类分级（原 z-sense，2026-12-21 核实已更名） |
| [z-security-supplychain](https://github.com/z-opc-foundation/z-security-supplychain) | 软件供应链安全与准入工作台（安全线供应链面）——SBOM + 依赖漏洞 + 许可证 + 制品验签 + 准入闸 |
| [z-security-telemetry](https://github.com/z-opc-foundation/z-security-telemetry) | 终端采集与遥测引擎（终端安全线事实来源）——事件模型 + 5 类探测器 + 编排 + 去重 + NDJSON 导出 |
| [z-security-threatintel](https://github.com/z-opc-foundation/z-security-threatintel) | 威胁情报与狩猎工作台（终端安全线情报面）——IOC 库 + 导入校验 + 指标比对 + 狩猎 |
| [z-security-threatmodel](https://github.com/z-opc-foundation/z-security-threatmodel) | 威胁建模与风险评估工作台（安全线设计期）——DFD + STRIDE + 攻击树 + DREAD + 覆盖矩阵 |
| [z-security-vuln](https://github.com/z-opc-foundation/z-security-vuln) | 脆弱性管理工作台（安全线处置闭环）——漏洞/资产目录 + 状态机 + SLA + 例外到期 + 逾期复测 |
| [z-security-watermark](https://github.com/z-opc-foundation/z-security-watermark) | 水印引擎（数据安全线水印段）——显式文字/图片隐写/盲水印，三种技术成对「打+验」（原 z-watermark，2026-12-21 核实已更名） |
| [z-skill](https://github.com/z-opc-foundation/z-skill) | Skill 平台聚合器——归一化各家 Skill 形状，再按各家 API 形状发回 |
| [z-surl](https://github.com/z-opc-foundation/z-surl) | 短网址服务——短码生成/解析/命中统计，starter 一行集成 |
| [z-task](https://github.com/z-opc-foundation/z-task) | 任务协作平台——项目空间/看板/任务卡片（看板范式，对标 Trello·Teambition） |
| [z-team](https://github.com/z-opc-foundation/z-team) | 数字员工协同域——全栈独立仓，自 z-opc 毕业 |
| [z-trade](https://github.com/z-opc-foundation/z-trade) | 交易域独立仓——自 z-opc reactor 迁出 |
| [z-training](https://github.com/z-opc-foundation/z-training) | 培训线——课程/路径/考试/素材/视频/积分（自 z-team-org-learning 独立成仓并更名 training） |
| [z-tsdb](https://github.com/z-opc-foundation/z-tsdb) | 自研 Java 17 嵌入式时序数据库——标签索引/时间分区/WAL/列式压缩段 + 降采样聚合 |
| [z-util](https://github.com/z-opc-foundation/z-util) | 底层 Java 工具库——89 个模块 POM，Java 8/17 口径，按需引用按需升级 |
| [z-vector](https://github.com/z-opc-foundation/z-vector) | 自研 Java 向量数据库——嵌入式+可独立部署，ANN+Payload 过滤，兼容 Qdrant REST |
| [z-voice-demo](https://github.com/z-opc-foundation/z-voice-demo) | 语音链路 demo——流式识别→kernel LLM→流式 TTS→可打断 的契约验证实现 |
| [z-webide](https://github.com/z-opc-foundation/z-webide) | 企业级 WebIDE 后端——Git 仓/共享目录秒变 code-server 实例，全生命周期管理 |
| [z-wf](https://github.com/z-opc-foundation/z-wf) | 自研流程引擎——不依赖 Camunda/Flowable，定义层与运行时全自研 |
