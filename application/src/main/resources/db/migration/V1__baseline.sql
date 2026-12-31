-- Yuni3 MySQL baseline. Keep identifiers and data semantics aligned with the
-- SQLite source that is migrated by deploy/migration/migrate_sqlite_to_mysql.py.

CREATE TABLE `receive_message` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `time_stamp` BIGINT NOT NULL,
    `format_time` VARCHAR(32) NULL,
    `self_id` BIGINT NOT NULL,
    `message_type` VARCHAR(64) NULL,
    `sub_type` VARCHAR(64) NULL,
    `message_id` BIGINT NOT NULL,
    `sender_id` BIGINT NOT NULL,
    `sender_name` VARCHAR(255) NULL,
    `role` VARCHAR(32) NULL,
    `to_log_str` LONGTEXT NULL,
    `raw_message` LONGTEXT NOT NULL,
    `group_id` BIGINT NULL,
    `message_format` VARCHAR(32) NULL,
    `real_id` BIGINT NULL,
    `is_plain_text` TINYINT(1) NULL,
    `is_self_sent` TINYINT(1) NULL,
    `is_command` TINYINT(1) NULL,
    `message_segments` LONGTEXT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_receive_message_group_time` (`group_id`, `time_stamp`),
    KEY `idx_receive_message_time_group` (`time_stamp`, `group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `plugin_call` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `time_stamp` BIGINT NOT NULL,
    `format_time` VARCHAR(32) NULL,
    `bot_id` BIGINT NULL,
    `message_id` BIGINT NOT NULL,
    `to_log_str` LONGTEXT NULL,
    `sender_id` BIGINT NOT NULL,
    `group_id` BIGINT NULL,
    `plugin_module` VARCHAR(255) NULL,
    `plugin_id` VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    `plugin_name` VARCHAR(255) NULL,
    `plugin_description` TEXT NULL,
    `plugin_author` VARCHAR(255) NULL,
    `plugin_detector_type` VARCHAR(64) NOT NULL,
    `plugin_function_type` VARCHAR(64) NULL,
    `icon` TEXT NULL,
    `home_page` TEXT NULL,
    `source_code_address` TEXT NULL,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `group_plugin_ability` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `group_id` BIGINT NOT NULL,
    `plugin_id` VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    `ability` TINYINT(1) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_plugin_ability_group_plugin` (`group_id`, `plugin_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `group_user_plugin_permission` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `group_id` BIGINT NOT NULL,
    `plugin_id` VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    `user_id` BIGINT NOT NULL,
    -- MyBatis-Plus 当前按枚举名称写入该列（如 MASTER/ADMIN/USER/BLOCKED）。
    -- 保留字符串语义，避免 MySQL 严格模式拒绝 SQLite 曾接受的枚举名。
    `permission_level` VARCHAR(32) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_user_plugin_permission` (`group_id`, `plugin_id`, `user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `user_steam_id` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NULL,
    `steam_id` VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    PRIMARY KEY (`id`),
    KEY `idx_user_steam_id_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `group_mc_server` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `group_id` BIGINT NULL,
    `server_name` VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    `server_addr` VARCHAR(1024) NULL,
    PRIMARY KEY (`id`),
    KEY `idx_group_mc_server_group_name` (`group_id`, `server_name`(191))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `daily_news_group_enable` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `groupId` BIGINT NULL,
    `black` INT NULL,
    `white` INT NULL,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
