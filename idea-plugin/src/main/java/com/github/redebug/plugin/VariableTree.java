package com.github.redebug.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import java.util.*;

/** Expands captured JSON on demand; never instantiates or evaluates business objects. */
final class VariableTree {
    private VariableTree() {}

    static DefaultTreeModel model(List<CapturedValue> variables) {
        DefaultMutableTreeNode root = new DefaultMutableTreeNode("Variables");
        for (CapturedValue variable : variables) root.add(node(variable.name, variable.value, 0));
        return new DefaultTreeModel(root);
    }

    private static DefaultMutableTreeNode node(String name, JsonElement value, int depth) {
        if (value == null) return new DefaultMutableTreeNode(name + " = [not captured]");
        if (value.isJsonNull() || value.isJsonPrimitive()) return new DefaultMutableTreeNode(name + " = " + value);
        if (value.isJsonObject() && value.getAsJsonObject().has("ref")) {
            return new DefaultMutableTreeNode(name + " → object #" + value.getAsJsonObject().get("ref"));
        }
        String label = name;
        if (value.isJsonArray()) label += " [" + value.getAsJsonArray().size() + "]";
        else {
            JsonObject object = value.getAsJsonObject();
            if (object.has("type") && object.get("type").isJsonPrimitive()) label += " : "
                + object.get("type").getAsString() + (object.has("objectId") ? " #" + object.get("objectId") : "");
        }
        return new LazyNode(label, result -> {
            if (depth >= 32) { result.add(new DefaultMutableTreeNode("[viewer depth limit]")); return; }
            if (value.isJsonArray()) {
                int index = 0;
                for (JsonElement item : value.getAsJsonArray()) result.add(node("[" + index++ + "]", item, depth + 1));
                return;
            }
            JsonObject object = value.getAsJsonObject();
            if (object.has("type") && object.get("type").isJsonPrimitive()) {
                if (object.has("fields") && object.get("fields").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> field : object.getAsJsonObject("fields").entrySet()) {
                        result.add(node(field.getKey(), field.getValue(), depth + 1));
                    }
                }
                if (object.has("items")) result.add(node("items", object.get("items"), depth + 1));
                if (object.has("truncated") && object.get("truncated").isJsonPrimitive()
                    && object.get("truncated").getAsBoolean()) result.add(new DefaultMutableTreeNode("[capture truncated]"));
            } else {
                for (Map.Entry<String, JsonElement> field : object.entrySet()) result.add(node(field.getKey(), field.getValue(), depth + 1));
            }
        });
    }

    private static final class LazyNode extends DefaultMutableTreeNode {
        private java.util.function.Consumer<DefaultMutableTreeNode> loader;
        LazyNode(String label, java.util.function.Consumer<DefaultMutableTreeNode> loader) { super(label); this.loader = loader; }
        private void load() {
            if (loader == null) return;
            java.util.function.Consumer<DefaultMutableTreeNode> action = loader; loader = null; action.accept(this);
        }
        @Override public int getChildCount() { load(); return super.getChildCount(); }
        @Override public TreeNode getChildAt(int index) { load(); return super.getChildAt(index); }
        @Override public Enumeration<TreeNode> children() { load(); return super.children(); }
        @Override public boolean isLeaf() { return loader == null && super.isLeaf(); }
    }
}
