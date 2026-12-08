package com.sprig.persistence.probe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class StorageBoundaryProbeTest {

    @TempDir
    Path tempDir;

    @Test
    void sqliteEnforcesForeignKeysAndRollsBackShortTransaction() throws SQLException {
        SqliteProbe probe = new SqliteProbe(tempDir.resolve("probe.db"));
        probe.initSchema();

        // 插入不存在的 node_id 必须因外键约束失败
        assertThrows(SQLException.class, () -> probe.insertMessage("m1", "missing-node", "内容"));

        // 同事务内 node_id 为 null 触发失败，整个事务应回滚，workspaces 不应留下脏数据
        assertThrows(SQLException.class,
                () -> probe.insertWorkspaceAndNode("ws-1", "测试工作区", null, "节点"));
        assertEquals(0, probe.countWorkspaces());

        // 正常写入应成功
        probe.insertWorkspaceAndNode("ws-1", "测试工作区", "node-1", "初始节点");
        assertEquals(1, probe.countWorkspaces());
    }

    @Test
    void sqliteInstrMatchesChineseShortWords() throws SQLException {
        SqliteProbe probe = new SqliteProbe(tempDir.resolve("chinese.db"));
        probe.initSchema();
        probe.insertWorkspaceAndNode("ws-1", "课程设计", "node-1", "需求分析");
        probe.insertMessage("m1", "node-1", "我们需要核对课程要求与评分标尺。");
        probe.insertMessage("m2", "node-1", "这里只讨论界面配色方案。");

        List<String> courseHits = probe.searchMessagesBySubstring("课程");
        assertEquals(1, courseHits.size());
        assertTrue(courseHits.getFirst().contains("课程要求"));

        List<String> reqHits = probe.searchMessagesBySubstring("课程要求");
        assertEquals(1, reqHits.size());
    }

    @Test
    void workspaceFileProbeReadsWritesAndBlocksTraversal() throws IOException {
        Path workspaceRoot = tempDir.resolve("ws");
        WorkspaceFileProbe fileProbe = new WorkspaceFileProbe(workspaceRoot);

        fileProbe.writeUtf8("nodes/n1/cognition.md", "# 认知\n确认使用 Java 21。");
        String content = fileProbe.readUtf8("nodes/n1/cognition.md");
        assertTrue(content.contains("Java 21"));

        // 路径穿越应被拒绝
        assertThrows(SecurityException.class, () -> fileProbe.writeUtf8("../outside.txt", "evil"));
        assertThrows(SecurityException.class, () -> fileProbe.readUtf8("nodes/../../outside.txt"));

        // 写入目标为已存在的目录时应抛出 IOException
        Files.createDirectories(workspaceRoot.resolve("as-dir"));
        assertThrows(IOException.class, () -> fileProbe.writeUtf8("as-dir", "fail"));
    }

    @Test
    void workspaceFileProbeBlocksSymlinkEscapeWhenSupported() throws IOException {
        Path workspaceRoot = tempDir.resolve("ws-link");
        Path outsideDir = tempDir.resolve("outside");
        Files.createDirectories(outsideDir);
        Path secretFile = outsideDir.resolve("secret.txt");
        Files.writeString(secretFile, "top-secret");

        WorkspaceFileProbe fileProbe = new WorkspaceFileProbe(workspaceRoot);
        Path linkPath = workspaceRoot.resolve("escape-link");
        try {
            Files.createSymbolicLink(linkPath, outsideDir);
        } catch (UnsupportedOperationException | IOException ex) {
            // Windows 无开发者模式或管理员权限时可能禁止创建符号链接，跳过而非静默失败
            assumeTrue(false, "Symbolic links not permitted in current Windows environment: " + ex.getMessage());
            return;
        }

        assertThrows(SecurityException.class, () -> fileProbe.readUtf8("escape-link/secret.txt"));
    }
}
