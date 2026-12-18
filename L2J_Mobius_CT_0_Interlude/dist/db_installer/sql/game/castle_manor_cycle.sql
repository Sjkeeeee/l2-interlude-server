CREATE TABLE IF NOT EXISTS `castle_manor_cycle` (
  `id` TINYINT PRIMARY KEY,
  `last_approval` BIGINT NOT NULL,
  `last_refresh` BIGINT NOT NULL,
  `pending_step` BIGINT NOT NULL
) ENGINE=InnoDB;
