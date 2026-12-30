-- Phantom Imitation Learning Profiles (Stage 2, Part 2: //phantom record)
-- Stores versioned gameplay profiles recorded from real player/GM sessions.

CREATE TABLE IF NOT EXISTS `phantom_imitation_profiles` (
  `profile_id` VARCHAR(128) NOT NULL,
  `version` INT UNSIGNED NOT NULL,
  `archetype` VARCHAR(24) NOT NULL,
  `level_band` SMALLINT UNSIGNED NOT NULL,
  `zone_key` VARCHAR(64) NOT NULL,
  `author_name` VARCHAR(48) NOT NULL DEFAULT '',
  `recorded_at` BIGINT NOT NULL DEFAULT 0,
  `active` TINYINT(1) NOT NULL DEFAULT 0,
  `payload` MEDIUMTEXT NOT NULL,
  PRIMARY KEY (`profile_id`, `version`),
  KEY `idx_pip_lookup` (`archetype`, `level_band`, `active`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
