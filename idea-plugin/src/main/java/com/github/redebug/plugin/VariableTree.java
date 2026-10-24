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
        if (value == null) return new DefaultMutableTreeNode(ReDebugBundle.parts(name + " = ", ReDebugBundle.term("[not captured]")));
        if (value.isJsonNull() || value.isJsonPrimitive()) return new DefaultMutableTreeNode(name + " = " + value);
        if (value.isJsonObject() && value.getAsJsonObject().has("ref")) {
            return new DefaultMutableTreeNode(ReDebugBundle.term("%s → object #%s", name, value.getAsJsonObject().get("ref")));
        }
        String label = name;
        if (value.isJsonArray()) label += " [" + value.getAsJsonArray().size() + "]";
        else {
            JsonObject object = value.getAsJsonObject();
            if (object.has("type") && object.get("type").isJsonPrimitive()) label += " : "
                + object.get("type").getAsString() + (object.has("objectId") ? " #" + object.get("objectId") : "");
        }
        return new LazyNode(label, result -> {
            if (depth >= 32) { result.add(new DefaultMutableTreeNode(ReDebugBundle.term("[viewer depth limit]"))); return; }
            for (Map.Entry<String, JsonElement> child : FrozenValue.children(value)) {
                if ("[capture truncated]".equals(child.getKey())) result.add(new DefaultMutableTreeNode(ReDebugBundle.term(child.getKey())));
                else result.add(node(child.getKey(), child.getValue(), depth + 1));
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
