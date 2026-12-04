package com.github.redebug.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.xdebugger.frame.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Renders frozen JSON only: no evaluator, modifier, class loading or business method calls. */
final class HistoryXValue extends XValue {
    private static final int PAGE = 100;
    private final JsonElement value;
    private final int depth;
    private final BooleanSupplier current;
    HistoryXValue(JsonElement value, int depth, BooleanSupplier current) {
        this.value = value; this.depth = depth; this.current = current;
    }
    @Override public void computePresentation(XValueNode node, XValuePlace place) {
        if (node.isObsolete() || !current.getAsBoolean()) return;
        String type = null;
        String summary;
        boolean children = false;
        if (value == null) summary = ReDebugBundle.message("[not captured]");
        else if (value.isJsonNull() || value.isJsonPrimitive()) summary = value.toString();
        else if (value.isJsonArray()) { summary = ReDebugBundle.message("size = %s", value.getAsJsonArray().size()); children = true; }
        else {
            JsonObject object = value.getAsJsonObject();
            if (FrozenValue.reference(value)) summary = ReDebugBundle.message("→ object #%s", object.get("ref"));
            else {
                type = object.has("type") && object.get("type").isJsonPrimitive() ? object.get("type").getAsString() : "object";
                summary = object.has("objectId") ? "#" + object.get("objectId") : "{…}";
                children = true;
            }
        }
        if (summary.length() > 500) summary = summary.substring(0, 500) + "…";
        node.setPresentation(null, type, summary, children);
    }
    @Override public void computeChildren(XCompositeNode node) {
        if (node.isObsolete() || !current.getAsBoolean()) return;
        if (depth >= 32) { node.setErrorMessage(ReDebugBundle.message("Viewer depth limit")); return; }
        page(node, FrozenValue.children(value), 0);
    }

    private void page(XCompositeNode node, List<Map.Entry<String, JsonElement>> entries, int offset) {
        if (node.isObsolete() || !current.getAsBoolean()) return;
        int end = Math.min(entries.size(), offset + PAGE);
        XValueChildrenList values = new XValueChildrenList(end - offset);
        for (int i = offset; i < end; i++) {
            Map.Entry<String, JsonElement> entry = entries.get(i);
            values.add(entry.getKey(), new HistoryXValue(entry.getValue(), depth + 1, current));
        }
        node.addChildren(values, end == entries.size());
        if (end < entries.size()) node.tooManyChildren(entries.size() - end, () -> page(node, entries, end));
    }
}
