-- ============================================================
-- z-oss 对象存储数据库（幂等初始化 + 旧结构对齐）
-- 字段以 z-oss-core 实体为准：OssUser / OssBucket / OssObject / OssPart / OssMultipart
-- 本脚本无 DROP / TRUNCATE / 删列 / 硬编码种子账号；可重复执行
-- ============================================================

CREATE DATABASE IF NOT EXISTS `z_oss` CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE `z_oss`;

-- 用户表
CREATE TABLE IF NOT EXISTS `oss_user`
(
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username` VARCHAR(64) NOT NULL COMMENT '用户名',
    `access_key` VARCHAR(64) DEFAULT NULL COMMENT 'AccessKey',
    `secret_key` VARCHAR(128) DEFAULT NULL COMMENT 'SecretKey',
    `status` TINYINT NOT NULL DEFAULT 1 COMMENT '状态: 0=禁用, 1=启用',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0=正常, 1=已删',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`),
    UNIQUE KEY `uk_access_key` (`access_key`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'OSS 用户表';

-- 桶表
CREATE TABLE IF NOT EXISTS `oss_bucket`
(
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name` VARCHAR(128) NOT NULL COMMENT '桶名',
    `user_id` BIGINT DEFAULT NULL COMMENT '所属用户',
    `region` VARCHAR(32) DEFAULT 'default' COMMENT '区域',
    `policy` TEXT COMMENT '桶策略 JSON',
    `acl` VARCHAR(32) DEFAULT 'private' COMMENT '访问控制',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0=正常, 1=已删',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_name` (`name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'OSS 桶表';

-- 对象元数据表
CREATE TABLE IF NOT EXISTS `oss_object`
(
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `bucket_id` BIGINT NOT NULL COMMENT '桶ID',
    `bucket_name` VARCHAR(128) NOT NULL COMMENT '桶名',
    `object_key` VARCHAR(1024) NOT NULL COMMENT '对象 key',
    `object_name` VARCHAR(255) DEFAULT NULL COMMENT '对象名',
    `content_type` VARCHAR(128) DEFAULT 'application/octet-stream' COMMENT 'MIME 类型',
    `content_length` BIGINT DEFAULT 0 COMMENT '字节数',
    `etag` VARCHAR(64) DEFAULT NULL COMMENT 'ETag',
    `storage_path` VARCHAR(1024) DEFAULT NULL COMMENT '本地存储路径',
    `user_id` BIGINT DEFAULT NULL COMMENT '所属用户',
    `version_id` VARCHAR(64) DEFAULT NULL COMMENT '版本ID',
    `is_folder` TINYINT NOT NULL DEFAULT 0 COMMENT '是否文件夹',
    `metadata` TEXT COMMENT '自定义元数据 JSON',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0=正常, 1=已删',
    PRIMARY KEY (`id`),
    KEY `idx_bucket_id` (`bucket_id`),
    KEY `idx_object_key` (`object_key`(255)),
    KEY `idx_user_id` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'OSS 对象元数据表';

-- 分片表
CREATE TABLE IF NOT EXISTS `oss_part`
(
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `multipart_id` BIGINT DEFAULT NULL COMMENT '分片会话ID',
    `part_number` INT NOT NULL COMMENT '分片号 (1-10000)',
    `etag` VARCHAR(128) DEFAULT NULL COMMENT 'part ETag',
    `size` BIGINT NOT NULL DEFAULT 0 COMMENT '字节数',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_multipart_part` (`multipart_id`, `part_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'OSS 分片表';

-- 分片上传会话表
CREATE TABLE IF NOT EXISTS `oss_multipart`
(
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `upload_id` VARCHAR(128) NOT NULL COMMENT '分片上传会话ID',
    `bucket_id` BIGINT DEFAULT NULL COMMENT '桶ID',
    `object_key` VARCHAR(1024) NOT NULL COMMENT '归并后的对象键',
    `user_id` BIGINT DEFAULT NULL COMMENT '发起者ID',
    `part_size` BIGINT DEFAULT NULL COMMENT '分片大小（字节）',
    `total_parts` INT DEFAULT 0 COMMENT '总分片数',
    `uploaded_parts` INT NOT NULL DEFAULT 0 COMMENT '已上传分片数',
    `status` TINYINT NOT NULL DEFAULT 0 COMMENT '状态: 0进行中 1已完成 2已放弃',
    `expire_time` DATETIME DEFAULT NULL COMMENT '过期时间',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_upload_id` (`upload_id`),
    KEY `idx_expire_status` (`status`, `expire_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'OSS 分片上传会话表';

-- 以下为旧库结构对齐：仅加列 / 放宽约束 / 改类型，对已新建的表全部为空操作

SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_user` ADD COLUMN `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_user' AND COLUMN_NAME = 'create_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_user` ADD COLUMN `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_user' AND COLUMN_NAME = 'update_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_user` ADD COLUMN `deleted` TINYINT NOT NULL DEFAULT 0',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_user' AND COLUMN_NAME = 'deleted');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) > 0,
    CONCAT('ALTER TABLE `oss_user` MODIFY COLUMN `password` VARCHAR(128) NULL DEFAULT ', QUOTE('')),
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_user' AND COLUMN_NAME = 'password');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_bucket` ADD COLUMN `deleted` TINYINT NOT NULL DEFAULT 0',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_bucket' AND COLUMN_NAME = 'deleted');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
ALTER TABLE `oss_bucket` MODIFY COLUMN `policy` TEXT;

SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_object` ADD COLUMN `user_id` BIGINT DEFAULT NULL',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_object' AND COLUMN_NAME = 'user_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_object` ADD COLUMN `version_id` VARCHAR(64) DEFAULT NULL',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_object' AND COLUMN_NAME = 'version_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_object` ADD COLUMN `is_folder` TINYINT NOT NULL DEFAULT 0',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_object' AND COLUMN_NAME = 'is_folder');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_object` ADD COLUMN `deleted` TINYINT NOT NULL DEFAULT 0',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_object' AND COLUMN_NAME = 'deleted');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_part` ADD COLUMN `multipart_id` BIGINT DEFAULT NULL',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_part' AND COLUMN_NAME = 'multipart_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_part` ADD COLUMN `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_part' AND COLUMN_NAME = 'create_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
ALTER TABLE `oss_part` MODIFY COLUMN `upload_id` VARCHAR(64) NULL DEFAULT NULL;
ALTER TABLE `oss_part` MODIFY COLUMN `object_key` VARCHAR(1024) NULL DEFAULT NULL;

SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `bucket_id` BIGINT DEFAULT NULL',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'bucket_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `user_id` BIGINT DEFAULT NULL',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'user_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `part_size` BIGINT DEFAULT NULL',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'part_size');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `uploaded_parts` INT NOT NULL DEFAULT 0',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'uploaded_parts');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `status` TINYINT NOT NULL DEFAULT 0',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'status');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'create_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `oss_multipart` ADD COLUMN `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP',
    'DO 0') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'z_oss' AND TABLE_NAME = 'oss_multipart' AND COLUMN_NAME = 'update_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
ALTER TABLE `oss_multipart` MODIFY COLUMN `bucket_name` VARCHAR(128) NULL DEFAULT NULL;
ALTER TABLE `oss_multipart` MODIFY COLUMN `upload_id` VARCHAR(128) NOT NULL;
