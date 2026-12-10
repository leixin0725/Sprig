package com.sprig.ui;

import com.sprig.domain.TopicNode;
import javafx.geometry.Insets;
import javafx.scene.control.ContextMenu;
import javafx.scene.input.MouseButton;
import javafx.scene.input.KeyCode;
import java.util.function.BiConsumer;
import static com.sprig.ui.Workbench.item;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 左侧话题树导航面板：展示层级、归档标记并提供建枝、归档与删除入口。
 */
public final class TopicTreePanel extends BorderPane {

    private final TreeView<TopicNode> treeView = new TreeView<>();
    private final Button btnNewChild = new Button("分支");
    private final Button btnArchive = new Button("归档");
    private final Button btnDelete = new Button("删除");

    private final Map<String, TreeItem<TopicNode>> itemMap = new HashMap<>();
    private final BiConsumer<String, TopicNode> action;
    private Consumer<TopicNode> onCreateChild = n -> {
    };
    private Consumer<TopicNode> onToggleArchive = n -> {
    };
    private Consumer<TopicNode> onDeleteNode = n -> {
    };

    TopicTreePanel(BiConsumer<String, TopicNode> action) {
        this.action = action;
        initLayout();
        bindEvents();
    }

    private void initLayout() {
        Label title = new Label("");
        title.getStyleClass().add("section-title");

        HBox actions = new HBox(4, btnNewChild, btnArchive, btnDelete);
        actions.setAlignment(Pos.CENTER_RIGHT);

        HBox header = new HBox(6, title, actions);
        HBox.setHgrow(title, Priority.ALWAYS);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(8, 8, 6, 8));
        header.getStyleClass().add("panel-header");

        treeView.setShowRoot(true);
        treeView.setCellFactory(tv -> new TreeCell<>() {
            {
                setOnMouseClicked(e -> {
                    if (getItem() != null && e.getButton() == MouseButton.PRIMARY) {
                        action.accept(e.getClickCount() == 2 ? "open" : "preview", getItem());
                    }
                });
            }
            @Override
            protected void updateItem(TopicNode item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    setContextMenu(null);
                    setStyle("");
                } else {
                    setGraphic(Icons.glyph(item.forkSourceMessageId() != null ? "git-branch" : "message-square"));
                    setContextMenu(menu(item));
                    String suffix = item.archived() ? " [已归档]" : "";
                    setText(item.title() + suffix);
                    setStyle(item.archived() ? "-fx-opacity: 0.55;" : "");
                }
            }
        });

        setTop(header);
        setCenter(treeView);
        setPrefWidth(250);
    }

    private void bindEvents() {
        treeView.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER && getSelectedNode() != null) action.accept("open", getSelectedNode());
        });
        treeView.getSelectionModel().selectedItemProperty().addListener((obs, oldItem, newItem) -> {
            TopicNode node = newItem == null ? null : newItem.getValue();
            updateButtonStates(node);

        });
        btnNewChild.setOnAction(e -> {
            TopicNode selected = getSelectedNode();
            if (selected != null) {
                onCreateChild.accept(selected);
            }
        });
        btnArchive.setOnAction(e -> {
            TopicNode selected = getSelectedNode();
            if (selected != null) {
                onToggleArchive.accept(selected);
            }
        });
        btnDelete.setOnAction(e -> {
            TopicNode selected = getSelectedNode();
            if (selected != null) {
                onDeleteNode.accept(selected);
            }
        });
    }

    public void setNodes(List<TopicNode> nodes, String selectNodeId) {
        if (nodes == null || nodes.isEmpty()) {
            treeView.setRoot(null);
            updateButtonStates(null);
            return;
        }
        itemMap.clear();
        for (TopicNode node : nodes) {
            TreeItem<TopicNode> item = new TreeItem<>(node);
            item.setExpanded(true);
            itemMap.put(node.id(), item);
        }
        TreeItem<TopicNode> rootItem = null;
        for (TopicNode node : nodes) {
            TreeItem<TopicNode> item = itemMap.get(node.id());
            if (node.parentId() == null) {
                rootItem = item;
            } else {
                TreeItem<TopicNode> parentItem = itemMap.get(node.parentId());
                if (parentItem != null) {
                    parentItem.getChildren().add(item);
                }
            }
        }
        treeView.setRoot(rootItem);
        TreeItem<TopicNode> target = selectNodeId != null ? itemMap.get(selectNodeId) : rootItem;
        if (target == null) {
            target = rootItem;
        }
        if (target != null) {
            treeView.getSelectionModel().select(target);
            updateButtonStates(target.getValue());
        }
    }

    private ContextMenu menu(TopicNode node) {
        ContextMenu menu = new ContextMenu(item("打开", () -> action.accept("open", node)),
                item("在侧边打开", () -> action.accept("side", node)),
                item("重命名", () -> action.accept("rename", node)));
        if (!node.archived()) {
            menu.getItems().addAll(item("创建子话题", () -> onCreateChild.accept(node)),
                    item("引用到当前对话", () -> action.accept("reference", node)));
        }
        if (node.parentId() != null) {
            menu.getItems().addAll(item(node.archived() ? "恢复" : "归档", () -> onToggleArchive.accept(node)),
                    item("删除子树…", () -> onDeleteNode.accept(node)));
        }
        return menu;
    }

    void select(String id) {
        if (id == null) treeView.getSelectionModel().clearSelection();
        else treeView.getSelectionModel().select(itemMap.get(id));
    }

    public TopicNode getSelectedNode() {
        TreeItem<TopicNode> item = treeView.getSelectionModel().getSelectedItem();
        return item == null ? null : item.getValue();
    }

    public void setOnCreateChild(Consumer<TopicNode> onCreateChild) {
        this.onCreateChild = Objects.requireNonNull(onCreateChild);
    }

    public void setOnToggleArchive(Consumer<TopicNode> onToggleArchive) {
        this.onToggleArchive = Objects.requireNonNull(onToggleArchive);
    }

    public void setOnDeleteNode(Consumer<TopicNode> onDeleteNode) {
        this.onDeleteNode = Objects.requireNonNull(onDeleteNode);
    }

    private void updateButtonStates(TopicNode node) {
        boolean hasNode = node != null;
        boolean isRoot = hasNode && node.parentId() == null;
        btnNewChild.setDisable(!hasNode || node.archived());
        btnArchive.setDisable(!hasNode || isRoot);
        btnArchive.setText(hasNode && node.archived() ? "恢复" : "归档");
        btnDelete.setDisable(!hasNode || isRoot);
    }
}
