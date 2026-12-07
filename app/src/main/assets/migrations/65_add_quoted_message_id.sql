-- 引用回复：用户消息记录它引用的是哪一条消息。
-- 只在 UI 渲染引用块用，不参与模型上下文——历史消息本来就在上下文里，
-- 再插一份引用内容等于重复喂 token。
ALTER TABLE `agent_messages` ADD COLUMN `quotedMessageId` TEXT;
