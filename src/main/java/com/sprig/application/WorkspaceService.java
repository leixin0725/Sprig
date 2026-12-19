package com.sprig.application;

import com.sprig.domain.ContextReference;
import com.sprig.domain.document.SourceDetail;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.WorkspacePreview;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 工作区与初始节点管理用例，协调真实目录、认知文件与数据库事务。
 */
public final class WorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceService.class);

    private final WorkspaceRepository workspaceRepository;
    private final NodeRepository nodeRepository;
    private final WorkspaceStorage workspaceStorage;
    private final DocumentService documents;

    public WorkspaceService(
            WorkspaceRepository workspaceRepository,
            NodeRepository nodeRepository,
            WorkspaceStorage workspaceStorage) {
        this(workspaceRepository, nodeRepository, workspaceStorage, null);
    }

    public WorkspaceService(
            WorkspaceRepository workspaceRepository,
            NodeRepository nodeRepository,
            WorkspaceStorage workspaceStorage,
            DocumentService documents) {
        this.workspaceRepository = Objects.requireNonNull(workspaceRepository, "workspaceRepository must not null");
        this.nodeRepository = Objects.requireNonNull(nodeRepository, "nodeRepository must not null");
        this.workspaceStorage = Objects.requireNonNull(workspaceStorage, "workspaceStorage must not null");
        this.documents = documents;
    }

    private static String normalizeName(String rawName) {
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty()) {
            throw new SprigException("工作区名称不能为空");
        }
        return name;
    }

    public synchronized Workspace renameWorkspace(String id, String rawName) {
        String name = normalizeName(rawName);
        Workspace ws = requireWorkspace(id);
        if (ws.name().equals(name)) return ws;
        Workspace renamed = new Workspace(id, name, ws.rootRelativePath(), ws.createdAt(), Instant.now());
        workspaceRepository.rename(renamed);
        return renamed;
    }

    public Workspace replacementFor(String id) {
        requireWorkspace(id);
        return listWorkspaces().stream().filter(ws -> !ws.id().equals(id)).findFirst()
                .orElse(null);
    }

    public boolean deleteWorkspace(String id) {
        Workspace ws = requireWorkspace(id);
        if (!id.matches("ws-[a-fA-F0-9-]+") || !ws.rootRelativePath().equals("workspaces/" + id)) {
            throw new SprigException("工作区目录异常，已取消删除");
        }
        workspaceRepository.delete(id);
        workspaceStorage.deleteWorkspaceDirectoryQuietly(ws.rootRelativePath());
        if (documents != null) {
            documents.invalidateWorkspace(id);
        }
        return java.nio.file.Files.notExists(workspaceStorage.resolveWorkspaceRoot(ws.rootRelativePath()));
    }

    private Workspace requireWorkspace(String id) {
        return workspaceRepository.findById(id).orElseThrow(() -> new SprigException("工作区不存在"));
    }

    public List<WorkspacePreview> recentWorkspaces(boolean all) {
        return workspaceRepository.recentWorkspaces(all ? -1 : 6);
    }

    /** 创建完成后文件可能已移动，保留成功引用供用户手动补发。 */
    public record FirstMessage(Workspace workspace, List<ContextReference> references, List<String> failures) {}

    public FirstMessage prepareFirstMessage(List<Path> paths, WorkspaceFileService files) {
        List<Path> sources = paths.stream().map(Path::toAbsolutePath).map(Path::normalize).distinct().toList();
        sources.forEach(files::validateImportSource);
        String rootId = "node-" + UUID.randomUUID();
        Workspace workspace = createNextWorkspace(rootId);
        List<ContextReference> references = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Path source : sources) {
            try {
                WorkspaceFileService.WorkspaceFileEntry entry = files.importFile(workspace.id(), "files", source);
                SourceDetail detail = null;
                if (!entry.editableText() && documents != null) {
                    try {
                        detail = documents.sourceDetail(workspace.id(), entry.relativePath());
                    } catch (RuntimeException ignored) {
                        // 来源快照只是引用展示与过期提示的增强，读取失败不让已成功的导入失败。
                    }
                }
                references.add(detail == null
                        ? new ContextReference("tmp-" + UUID.randomUUID(), rootId, ReferenceTargetType.FILE,
                                entry.relativePath(), entry.name(), ReferenceScope.TEMPORARY, Instant.now())
                        : new ContextReference("tmp-" + UUID.randomUUID(), rootId, ReferenceTargetType.FILE,
                                entry.relativePath(), entry.name(), ReferenceScope.TEMPORARY, Instant.now(),
                                detail.location(), detail.excerpt(), detail.version().sha256(),
                                detail.version().modifiedMillis(), detail.version().sizeBytes(), workspace.id()));
            } catch (RuntimeException ex) {
                failures.add(source.getFileName() + "（" + ex.getMessage() + "）");
            }
        }
        return new FirstMessage(workspace, List.copyOf(references), List.copyOf(failures));
    }

    private synchronized Workspace createNextWorkspace(String rootId) {
        HashSet<String> names = new HashSet<>();
        for (Workspace workspace : listWorkspaces()) names.add(workspace.name());
        String name = "新工作区";
        for (int suffix = 2; names.contains(name); suffix++) name = "新工作区 (" + suffix + ")";
        return createWorkspace(name, rootId);
    }

    public synchronized Workspace createWorkspace(String rawName) {
        return createWorkspace(rawName, "node-" + UUID.randomUUID());
    }

    private Workspace createWorkspace(String rawName, String rootNodeId) {
        String name = normalizeName(rawName);
        String workspaceId = "ws-" + UUID.randomUUID();
        String wsRelPath = "workspaces/" + workspaceId;
        String nodeRelPath = "nodes/" + rootNodeId;
        Instant now = Instant.now();

        Workspace workspace = new Workspace(workspaceId, name, wsRelPath, now, now);
        TopicNode rootNode = new TopicNode(
                rootNodeId,
                workspaceId,
                null,
                "主话题",
                nodeRelPath,
                null,
                null,
                false,
                now,
                now);

        try {
            workspaceStorage.ensureWorkspaceDirectories(wsRelPath);
            workspaceStorage.ensureNodeResources(wsRelPath, nodeRelPath, rootNode.title());
            workspaceRepository.createWithRootNode(workspace, rootNode);
            return workspace;
        } catch (RuntimeException ex) {
            // 数据库落库或初始化部分失败时清理刚创建的空目录，避免残留孤立目录
            workspaceStorage.deleteWorkspaceDirectoryQuietly(wsRelPath);
            log.error("创建工作区失败 name={}, workspaceId={}", name, workspaceId, ex);
            if (ex instanceof SprigException sprigEx) {
                throw sprigEx;
            }
            throw new SprigException("创建工作区失败: " + ex.getMessage(), ex);
        }
    }

    public List<Workspace> listWorkspaces() {
        return workspaceRepository.findAllOrderByUpdatedDesc();
    }

    public Workspace openOrCreateDefaultWorkspace() {
        List<Workspace> existing = workspaceRepository.findAllOrderByUpdatedDesc();
        if (!existing.isEmpty()) {
            Workspace first = existing.getFirst();
            ensureRootNodeAvailable(first);
            return first;
        }
        return createWorkspace("默认工作区");
    }

    public TopicNode getOrEnsureRootNode(Workspace workspace) {
        Objects.requireNonNull(workspace, "workspace must not be null");
        return ensureRootNodeAvailable(workspace);
    }

    public void ensureNodeResources(Workspace workspace, TopicNode node) {
        Objects.requireNonNull(workspace, "workspace must not be null");
        Objects.requireNonNull(node, "node must not be null");
        workspaceStorage.ensureWorkspaceDirectories(workspace.rootRelativePath());
        workspaceStorage.ensureNodeResources(workspace.rootRelativePath(), node.dirRelativePath(), node.title());
    }

    private TopicNode ensureRootNodeAvailable(Workspace workspace) {
        TopicNode root = nodeRepository.findRootByWorkspaceId(workspace.id())
                .orElseThrow(() -> new SprigException("工作区缺少主话题节点: " + workspace.id()));
        ensureNodeResources(workspace, root);
        return root;
    }
}
