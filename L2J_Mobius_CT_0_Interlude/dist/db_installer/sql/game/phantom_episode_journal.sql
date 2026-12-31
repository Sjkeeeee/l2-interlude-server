-- Phantom Episode Journal & Rolled-Up Learning Aggregates (Stage 2)
-- Records real gameplay episodes (hunting, deaths, retreats, raids, PvP, quests, parties)
-- and bounded statistical aggregates used by PhantomTacticEvolution.

CREATE TABLE IF NOT EXISTS `phantom_episode_journal` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `recorded_at` BIGINT NOT NULL,
  `phantom_id` INT NOT NULL DEFAULT 0,
  `episode_type` VARCHAR(24) NOT NULL,
  `level` SMALLINT UNSIGNED NOT NULL DEFAULT 1,
  `level_band` SMALLINT UNSIGNED NOT NULL DEFAULT 1,
  `class_id` SMALLINT NOT NULL DEFAULT 0,
  `archetype` VARCHAR(24) NOT NULL DEFAULT 'MELEE',
  `gear_grade` VARCHAR(8) NOT NULL DEFAULT 'NG',
  `buff_count` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  `buffer_present` TINYINT(1) NOT NULL DEFAULT 0,
  `buff_summary` VARCHAR(128) NOT NULL DEFAULT '',
  `party_size` TINYINT UNSIGNED NOT NULL DEFAULT 1,
  `party_comp` VARCHAR(96) NOT NULL DEFAULT 'SOLO',
  `spot_key` VARCHAR(96) NOT NULL DEFAULT '',
  `zone_name` VARCHAR(96) NOT NULL DEFAULT '',
  `mob_ids` VARCHAR(128) NOT NULL DEFAULT '',
  `route_key` VARCHAR(64) NOT NULL DEFAULT 'DIRECT',
  `tactic_profile` VARCHAR(48) NOT NULL DEFAULT 'BALANCED',
  `time_of_day` VARCHAR(16) NOT NULL DEFAULT 'DAY',
  `nearby_pop` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  `exp_per_hour` DOUBLE NOT NULL DEFAULT 0,
  `adena_per_hour` DOUBLE NOT NULL DEFAULT 0,
  `deaths` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  `potions_spent` INT UNSIGNED NOT NULL DEFAULT 0,
  `shots_spent` INT UNSIGNED NOT NULL DEFAULT 0,
  `duration_ms` BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `success` TINYINT(1) NOT NULL DEFAULT 1,
  `cause_of_death` VARCHAR(128) NOT NULL DEFAULT '',
  `reward` DOUBLE NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_pej_recorded_at` (`recorded_at`),
  KEY `idx_pej_arch_band_type` (`archetype`, `level_band`, `episode_type`),
  KEY `idx_pej_spot` (`spot_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `phantom_episode_aggregates` (
  `agg_key` VARCHAR(191) NOT NULL,
  `archetype` VARCHAR(24) NOT NULL,
  `level_band` SMALLINT UNSIGNED NOT NULL,
  `context_tag` VARCHAR(48) NOT NULL,
  `dimension` VARCHAR(32) NOT NULL,
  `option_key` VARCHAR(96) NOT NULL,
  `episodes` BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `sum_reward` DOUBLE NOT NULL DEFAULT 0,
  `sum_reward_sq` DOUBLE NOT NULL DEFAULT 0,
  `sum_exp_h` DOUBLE NOT NULL DEFAULT 0,
  `sum_adena_h` DOUBLE NOT NULL DEFAULT 0,
  `total_deaths` BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `successes` BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `updated_at` BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (`agg_key`),
  KEY `idx_pea_lookup` (`archetype`, `level_band`, `dimension`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
