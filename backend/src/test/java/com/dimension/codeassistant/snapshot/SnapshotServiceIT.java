package com.dimension.codeassistant.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.model.Position;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 真实 editor-host + 真实 MySQL 验证快照与回滚。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class SnapshotServiceIT {

    private static final Process HOST;
    private static final Path PROJECT_DIR;
    private static final int PORT;

    static {
        try {
            PROJECT_DIR = Path.of("target", "snapshot-it-" + System.nanoTime()).toAbsolutePath();
            Files.createDirectories(PROJECT_DIR);
            PORT = freePort();
            Path editorHostDir = Path.of("..", "editor-host").toAbsolutePath().normalize();
            ProcessBuilder builder = new ProcessBuilder("node", "server.mjs")
                    .directory(editorHostDir.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("EDITOR_PORT", Integer.toString(PORT));
            builder.environment().put("EDITOR_PROJECT_DIR", PROJECT_DIR.toString());
            HOST = builder.start();
            HOST.getOutputStream().close();
            waitForPort(PORT);
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void editorProperties(DynamicPropertyRegistry registry) {
        registry.add("assistant.editor.ws-url", () -> "ws://127.0.0.1:" + PORT + "/editor");
    }

    @AfterAll
    static void stopHost() throws InterruptedException {
        HOST.destroy();
        HOST.waitFor(5, TimeUnit.SECONDS);
    }

    @Autowired
    private SnapshotService snapshotService;

    @Autowired
    private SnapshotRepository snapshotRepository;

    @Autowired
    private EditorBridge editorBridge;

    @BeforeEach
    void reset() {
        snapshotRepository.deleteAll();
        editorBridge.replaceRange(new Position(0, 0), endPosition(editorBridge.getDocument()), "");
    }

    @Test
    void rollback_is_non_destructive_and_creates_new_snapshot() {
        String projectId = "project-" + System.nanoTime();
        editorBridge.insertAt(new Position(0, 0), "local hp = 100\n");
        String code1 = editorBridge.getDocument();
        Snapshot first = snapshotService.create(new SnapshotDraft(
                projectId, "", code1, "[]", "[]", "s1", "t1", null, null));

        editorBridge.insertAt(new Position(1, 0), "local atk = 10\n");
        String code2 = editorBridge.getDocument();
        Snapshot second = snapshotService.create(new SnapshotDraft(
                projectId, code1, code2, "[]", "[]", "s1", "t1", null, null));

        SnapshotService.RollbackResult result = snapshotService.rollback(first.snapshotId());

        assertThat(result.applied()).isTrue();
        assertThat(editorBridge.getDocument()).isEqualTo("");
        List<Snapshot> all = snapshotService.list(projectId);
        assertThat(all).hasSize(3);
        assertThat(all).extracting(Snapshot::snapshotId).contains(first.snapshotId(), second.snapshotId());
        assertThat(all.get(all.size() - 1).revertedFrom()).isEqualTo(first.snapshotId());
    }

    @Test
    void commit_current_editor_creates_incrementing_versions_and_diff() {
        String projectId = "project-commit-" + System.nanoTime();
        String firstCode = "local hp = 100\n";
        String secondCode = "local hp = 100\nlocal atk = 10\n";
        editorBridge.insertAt(new Position(0, 0), firstCode);

        Snapshot first = snapshotService.commitCurrent(projectId, "session-commit");

        assertThat(first.version()).isEqualTo(1);
        assertThat(first.beforeCode()).isEmpty();
        assertThat(first.afterCode()).isEqualTo(firstCode);
        assertThat(first.sourceSessionId()).isEqualTo("session-commit");

        editorBridge.replaceRange(new Position(0, 0), endPosition(firstCode), secondCode);
        Snapshot second = snapshotService.commitCurrent(projectId, "session-commit");

        assertThat(second.version()).isEqualTo(2);
        assertThat(second.beforeCode()).isEqualTo(firstCode);
        assertThat(second.afterCode()).isEqualTo(secondCode);
        assertThat(snapshotService.diff(first.snapshotId(), second.snapshotId())).contains("+local atk = 10");
    }

    @Test
    void stale_expected_version_is_rejected() {
        String projectId = "project-lock-" + System.nanoTime();
        snapshotService.create(new SnapshotDraft(projectId, "", "a", null, null, null, null, null, null));

        assertThatThrownBy(() -> snapshotService.create(
                new SnapshotDraft(projectId, "a", "b", null, null, null, null, 0L, null)))
                .isInstanceOf(OptimisticLockException.class);
    }

    @Test
    void diff_between_snapshots_shows_changes() {
        String projectId = "project-diff-" + System.nanoTime();
        Snapshot first = snapshotService.create(new SnapshotDraft(
                projectId, "", "local a = 1\n", null, null, null, null, null, null));
        Snapshot second = snapshotService.create(new SnapshotDraft(
                projectId, "local a = 1\n", "local a = 2\n", null, null, null, null, null, null));

        String diff = snapshotService.diff(first.snapshotId(), second.snapshotId());

        assertThat(diff).contains("-local a = 1").contains("+local a = 2");
    }

    private static Position endPosition(String code) {
        String[] lines = code.split("\n", -1);
        return new Position(lines.length - 1, lines[lines.length - 1].length());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void waitForPort(int port) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            try (var ignored = new java.net.Socket("127.0.0.1", port)) {
                return;
            } catch (IOException ex) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("editor-host did not start on port " + port);
    }
}
