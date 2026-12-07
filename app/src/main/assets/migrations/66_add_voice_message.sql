-- 语音条：消息携带一段音频文件。
-- 一条语音消息仍然有 content（转写文本，供模型理解），音频只用于播放与展示。
ALTER TABLE `agent_messages` ADD COLUMN `audioPath` TEXT;

-- 音频时长（毫秒）：气泡上显示「12″」，不必每次播放都去解析文件。
ALTER TABLE `agent_messages` ADD COLUMN `audioDurationMs` INTEGER;

-- 波形采样：逗号分隔的 0-100 整数，约 30 个点。录音时顺手算好落库，
-- 列表滚动时不用重读音频文件还原波形。
ALTER TABLE `agent_messages` ADD COLUMN `audioWaveform` TEXT;
