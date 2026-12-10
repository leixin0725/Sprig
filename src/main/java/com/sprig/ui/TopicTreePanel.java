package com.sprig.ui;

import com.sprig.domain.TopicNode;
import javafx.geometry.Insets;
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
    private final Button btnNewChild = new Button("+ 分支");
    private final Button btnArchive = new Button("归档");
    private final Button btnDelete = new Button("删除");

    private Consumer<TopicNode> onNodeSelected = n -> {
    };
    private Consumer<TopicNode> onCreateChild = n -> {
    };
    private Consumer<TopicNode> onToggleArchive = n -> {
    };
    private Consumer<TopicNode> onDeleteNode = n -> {
    };
    private boolean updatingSelection = false;

    public TopicTreePanel() {
        initLayout();
        bindEvents();
    }

    private void initLayout() {
        Label title = new Label("话题树");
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
            @Override
            protected void updateItem(TopicNode item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setStyle("");
                } else {
                    String prefix = item.forkSourceMessageId() != null ? "⑂ " : "";
                    String suffix = item.archived() ? " [已归档]" : "";
                    setText(prefix + item.title() + suffix);
                    setStyle(item.archived() ? "-fx-opacity: 0.55;" : "");
                }
            }
        });

        setTop(header);
        setCenter(treeView);
        setPrefWidth(250);
    }

    private void bindEvents() {
        treeView.getSelectionModel().selectedItemProperty().addListener((obs, oldItem, newItem) -> {
            TopicNode node = newItem == null ? null : newItem.getValue();
            updateButtonStates(node);
            if (!updatingSelection && node != null) {
                onNodeSelected.accept(node);
            }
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
        updatingSelection = true;
        try {
            if (nodes == null || nodes.isEmpty()) {
                treeView.setRoot(null);
                updateButtonStates(null);
                return;
            }
            Map<String, TreeItem<TopicNode>> itemMap = new HashMap<>();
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
        } finally {
            updatingSelection = false;
        }
    }

    public TopicNode getSelectedNode() {
        TreeItem<TopicNode> item = treeView.getSelectionModel().getSelectedItem();
        return item == null ? null : item.getValue();
    }

    public void setOnNodeSelected(Consumer<TopicNode> onNodeSelected) {
        this.onNodeSelected = Objects.requireNonNull(onNodeSelected);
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
