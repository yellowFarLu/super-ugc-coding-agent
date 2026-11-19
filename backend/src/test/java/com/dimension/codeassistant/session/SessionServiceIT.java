package com.dimension.codeassistant.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 MySQL 验证会话生命周期、软删、检索与 fork 上下文复制。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class SessionServiceIT {

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private MessageRepository messageRepository;

    @BeforeEach
    void reset() {
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
    }

    @Test
    void create_list_rename_and_soft_delete() {
        SessionRecord created = sessionService.create("u1", "   ");
        assertThat(created.title()).isEqualTo("新会话");
        assertThat(sessionService.list("u1")).extracting(SessionRecord::sessionId)
                .containsExactly(created.sessionId());
        assertThat(sessionService.list("u2")).isEmpty();

        SessionRecord renamed = sessionService.rename(created.sessionId(), "u1", "战斗系统");
        assertThat(renamed.title()).isEqualTo("战斗系统");

        sessionService.delete(created.sessionId(), "u1");
        assertThat(sessionService.list("u1")).isEmpty();
        assertThat(sessionRepository.find(created.sessionId()))
                .get()
                .extracting(SessionRecord::status)
                .isEqualTo("DELETED");
    }

    @Test
    void rename_rejects_foreign_session() {
        SessionRecord created = sessionService.create("u1", "我的会话");

        assertThatThrownBy(() -> sessionService.rename(created.sessionId(), "u2", "越权"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fork_with_inherit_copies_recent_ten_messages() {
        SessionRecord source = sessionService.create("u1", "原会话");
        for (int i = 1; i <= 12; i++) {
            sessionService.appendMessage(source.sessionId(), i % 2 == 0 ? "assistant" : "user", "消息" + i);
        }

        SessionRecord forked = sessionService.fork(source.sessionId(), "u1", true);

        assertThat(forked.title()).isEqualTo("原会话 副本");
        List<SessionMessage> copied = sessionService.messages(forked.sessionId());
        assertThat(copied).hasSize(10);
        assertThat(copied).extracting(SessionMessage::content)
                .containsExactly("消息3", "消息4", "消息5", "消息6", "消息7",
                        "消息8", "消息9", "消息10", "消息11", "消息12");
    }

    @Test
    void fork_without_inherit_starts_empty() {
        SessionRecord source = sessionService.create("u1", "原会话");
        sessionService.appendMessage(source.sessionId(), "user", "hello");

        SessionRecord forked = sessionService.fork(source.sessionId(), "u1", false);

        assertThat(sessionService.messages(forked.sessionId())).isEmpty();
    }

    @Test
    void search_matches_only_own_active_session_messages() {
        SessionRecord mine = sessionService.create("u1", "m1");
        sessionService.appendMessage(mine.sessionId(), "user", "背包里加一个道具");
        SessionRecord other = sessionService.create("u2", "m2");
        sessionService.appendMessage(other.sessionId(), "user", "背包里加一个道具");

        List<SessionMessage> hits = sessionService.search("u1", "背包");

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).sessionId()).isEqualTo(mine.sessionId());

        sessionService.delete(mine.sessionId(), "u1");
        assertThat(sessionService.search("u1", "背包")).isEmpty();
    }
}
