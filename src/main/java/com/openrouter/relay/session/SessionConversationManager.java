package com.openrouter.relay.session;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 统一负责一次聊天请求的会话加载、历史合并、串行保护和结果落库。
 * 有 session_id 时以服务端历史为基准，同时兼容客户端只发新消息或重发完整历史。
 */
public class SessionConversationManager {

    private static final int LOCK_STRIPES = 128;

    private final SessionStore sessionStore;
    private final Semaphore[] sessionLocks = new Semaphore[LOCK_STRIPES];

    public SessionConversationManager(SessionStore sessionStore) {
        this.sessionStore = sessionStore;
        for (int index = 0; index < sessionLocks.length; index++) {
            sessionLocks[index] = new Semaphore(1, true);
        }
    }

    public SessionTurn begin(ChatRequest request, String userId, String apiKeyId) {
        String requestedId = normalize(request.getSessionId());
        Semaphore semaphore = null;
        if (requestedId != null) {
            semaphore = lockFor(requestedId);
            try {
                semaphore.acquire();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw ApiException.unavailable("等待会话处理时被中断");
            }
        }
        try {
            Session session;
            String sessionId;
            if (requestedId != null) {
                Optional<Session> existing = sessionStore.find(requestedId);
                if (existing.isPresent()) {
                    if (!userId.equals(existing.get().getUserId())) {
                        throw ApiException.notFound("会话不存在");
                    }
                    session = existing.get();
                    sessionId = requestedId;
                } else {
                    LocalDateTime now = LocalDateTime.now();
                    Session created = Session.builder()
                            .id(requestedId)
                            .userId(userId)
                            .apiKeyId(apiKeyId)
                            .currentModel("")
                            .status("active")
                            .messages(new ArrayList<>())
                            .messageCount(0)
                            .createdAt(now)
                            .updatedAt(now)
                            .build();
                    session = sessionStore.save(created);
                    sessionId = requestedId;
                }
            } else {
                session = sessionStore.create(userId, apiKeyId);
                sessionId = session.getId();
            }

            List<Message> stored = copyMessages(session.getMessages());
            List<Message> incoming = copyMessages(request.getMessages());
            List<Message> effective = mergeMessages(stored, incoming);
            request.setSessionId(sessionId);
            request.setMessages(new ArrayList<>(effective));
            return new SessionTurn(sessionId, session, effective, semaphore);
        } catch (RuntimeException exception) {
            if (semaphore != null) {
                semaphore.release();
            }
            throw exception;
        }
    }

    static List<Message> mergeMessages(List<Message> stored, List<Message> incoming) {
        List<Message> incomingCopy = copyMessages(incoming);
        if (stored == null || stored.isEmpty()) {
            return incomingCopy;
        }
        List<Message> storedCopy = copyMessages(stored);
        int commonPrefix = commonPrefix(storedCopy, incomingCopy);
        if (commonPrefix == storedCopy.size()) {
            // 客户端发送了完整历史，或是在完整历史后追加了新消息。
            return incomingCopy;
        }
        if (incomingCopy.size() == 1) {
            // 单条消息通常表示本轮新输入，即使内容与历史首条相同也按新一轮追加。
            return concat(storedCopy, incomingCopy);
        }
        if (commonPrefix == incomingCopy.size()) {
            // 客户端发送的是已有历史的前缀，不回退服务端已保存的会话。
            return storedCopy;
        }
        if (commonPrefix > 0) {
            // 客户端重写了部分历史，以客户端本次完整上下文为准。
            return incomingCopy;
        }
        // 客户端只发送了新的一轮消息，追加到服务端历史。
        return concat(storedCopy, incomingCopy);
    }

    private static int commonPrefix(List<Message> left, List<Message> right) {
        int limit = Math.min(left.size(), right.size());
        int index = 0;
        while (index < limit && left.get(index).equals(right.get(index))) {
            index++;
        }
        return index;
    }

    private static List<Message> concat(List<Message> left, List<Message> right) {
        List<Message> merged = new ArrayList<>(left.size() + right.size());
        merged.addAll(left);
        merged.addAll(right);
        return merged;
    }

    private static List<Message> copyMessages(List<Message> messages) {
        return messages == null ? new ArrayList<>() : new ArrayList<>(messages);
    }

    private static String normalize(String sessionId) {
        return sessionId == null || sessionId.isBlank() ? null : sessionId.trim();
    }

    private Semaphore lockFor(String sessionId) {
        return sessionLocks[Math.floorMod(sessionId.hashCode(), sessionLocks.length)];
    }

    public final class SessionTurn implements AutoCloseable {
        private final String sessionId;
        private final Session session;
        private final List<Message> effectiveMessages;
        private final Semaphore semaphore;
        private final AtomicBoolean released = new AtomicBoolean();
        private boolean userPersisted;

        private SessionTurn(String sessionId, Session session, List<Message> effectiveMessages, Semaphore semaphore) {
            this.sessionId = sessionId;
            this.session = session;
            this.effectiveMessages = List.copyOf(effectiveMessages);
            this.semaphore = semaphore;
        }

        public String sessionId() {
            return sessionId;
        }

        public List<Message> effectiveMessages() {
            return effectiveMessages;
        }

        public void persistUserMessages(String modelId) {
            if (released.get() || userPersisted) {
                return;
            }
            session.setMessages(new ArrayList<>(effectiveMessages));
            session.setMessageCount(effectiveMessages.size());
            if (modelId != null && !modelId.isBlank()) {
                session.setCurrentModel(modelId);
            }
            sessionStore.save(session);
            userPersisted = true;
        }

        public void complete(String modelId, Message assistantMessage) {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            try {
                List<Message> messages = new ArrayList<>(effectiveMessages);
                if (assistantMessage != null) {
                    messages.add(assistantMessage);
                }
                session.setMessages(messages);
                session.setMessageCount(messages.size());
                if (modelId != null && !modelId.isBlank()) {
                    session.setCurrentModel(modelId);
                }
                sessionStore.save(session);
            } finally {
                releaseSemaphore();
            }
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                releaseSemaphore();
            }
        }

        private void releaseSemaphore() {
            if (semaphore != null) {
                semaphore.release();
            }
        }
    }
}
