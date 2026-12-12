-- 定时任务支持「每天固定时刻」触发。
-- mode 区分间隔重复和每日定点；dailyAt 存 HH:mm。
-- 已有任务默认落回 INTERVAL，行为不变。
ALTER TABLE `scheduled_tasks` ADD COLUMN `mode` TEXT NOT NULL DEFAULT 'INTERVAL';
ALTER TABLE `scheduled_tasks` ADD COLUMN `dailyAt` TEXT;
