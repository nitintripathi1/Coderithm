-- =============================================================
-- V10: Standardize RAG conversation and message table names to
-- conversations and messages.
-- =============================================================

ALTER TABLE chat_conversations RENAME TO conversations;
ALTER TABLE chat_messages RENAME TO messages;

ALTER INDEX idx_chat_conversations_user_repo RENAME TO idx_conversations_user_repo;
ALTER INDEX idx_chat_messages_conversation_created RENAME TO idx_messages_conversation_created;
ALTER TABLE messages RENAME CONSTRAINT chk_chat_messages_role TO chk_messages_role;
