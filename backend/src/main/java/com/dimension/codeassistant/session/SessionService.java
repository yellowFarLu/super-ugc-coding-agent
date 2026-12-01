package com.dimension.codeassistant.session;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;

/**
 * 会话管理：创建/列表/重命名/软删/检索/fork。fork 可选继承最近 N 轮上下文。
 */
@Service
public class SessionService {

    public static final int FORK_CONTEXT_WINDOW = 10;

    private final SessionRepository sessionRepository;
    private final MessageRepository messageRepository;

    public SessionService(SessionRepository sessionRepository, MessageRepository messageRepository) {
        this.sessionRepository = sessionRepository;
        this.messageRepository = messageRepository;
    }

    public SessionRecord create(String userId, String title) {
        requireText(userId, "userId");
        String resolvedTitle = title == null || title.isBlank() ? "新会话" : title.trim();
        SessionRecord session = new SessionRecord(
                newId(), userId, resolvedTitle, "ACTIVE", java.time.Instant.now(), java.time.Instant.now());
        sessionRepository.insert(session);
        return session;
    }

    public List<SessionRecord> list(String userId) {
        requireText(userId, "userId");
        return sessionRepository.listActive(userId);
    }

    public SessionRecord rename(String sessionId, String userId, String title) {
        requireText(title, "title");
        if (!sessionRepository.rename(sessionId, userId, title.trim())) {
            throw new IllegalArgumentException("session not found or not owned: " + sessionId);
        }
        return sessionRepository.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("session not found: " + sessionId));
    }

    public void delete(String sessionId, String userId) {
        if (!sessionRepository.softDelete(sessionId, userId)) {
            throw new IllegalArgumentException("session not found or not owned: " + sessionId);
        }
    }

    public List<SessionMessage> search(String userId, String keyword) {
        requireText(userId, "userId");
        requireText(keyword, "keyword");
        return messageRepository.search(userId, keyword.trim());
    }

    public SessionRecord fork(String sessionId, String userId, boolean inheritContext) {
        SessionRecord source = sessionRepository.find(sessionId)
                .filter(SessionRecord::active)
                .filter(item -> item.userId().equals(userId))
                .orElseThrow(() -> new IllegalArgumentException("session not found or not owned: " + sessionId));
        SessionRecord forked = create(userId, source.title() + " 副本");
        if (inheritContext) {
            for (SessionMessage message : messageRepository.recent(source.sessionId(), FORK_CONTEXT_WINDOW)) {
                messageRepository.append(newId(), forked.sessionId(), message.role(), message.content(), message.image());
            }
        }
        return forked;
    }

    public void appendMessage(String sessionId, String role, String content) {
        appendMessage(sessionId, role, content, null);
    }

    /** 用户消息可携带一张图片（data: URL），历史回放时在气泡中还原。 */
    public void appendMessage(String sessionId, String role, String content, String image) {
        requireText(sessionId, "sessionId");
        requireText(role, "role");
        messageRepository.append(newId(), sessionId, role, content == null ? "" : content, image);
    }

    public String userId(String sessionId) {
        return sessionRepository.find(sessionId).map(SessionRecord::userId).orElse(null);
    }

    public List<SessionMessage> messages(String sessionId) {
        return messageRepository.listBySession(sessionId);
    }

    /**
     * 带归属校验的消息读取：只能读取自己未删除会话的消息。
     */
    public List<SessionMessage> messages(String sessionId, String userId) {
        requireText(userId, "userId");
        sessionRepository.find(sessionId)
                .filter(SessionRecord::active)
                .filter(item -> item.userId().equals(userId))
                .orElseThrow(() -> new IllegalArgumentException("session not found or not owned: " + sessionId));
        return messageRepository.listBySession(sessionId);
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
