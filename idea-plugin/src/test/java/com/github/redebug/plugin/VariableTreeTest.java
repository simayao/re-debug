package com.github.redebug.plugin;

import com.google.gson.JsonParser;
import org.junit.Test;
import javax.swing.tree.DefaultMutableTreeNode;
import java.util.List;
import static org.junit.Assert.*;

public final class VariableTreeTest {
    @Test public void exposesNestedFieldsReferencesAndTruncationWithoutLosingLongValues() {
        String text = "x".repeat(500);
        CapturedValue value = new CapturedValue("order", JsonParser.parseString(
            "{\"type\":\"Order\",\"objectId\":1,\"fields\":{\"description\":\"" + text
                + "\",\"parent\":{\"ref\":1},\"lines\":{\"type\":\"List\",\"items\":[42],\"truncated\":true}}}"));
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) VariableTree.model(List.of(value)).getRoot();
        DefaultMutableTreeNode order = (DefaultMutableTreeNode) root.getChildAt(0);
        assertEquals("order : Order #1", order.toString());
        assertEquals("description = \"" + text + "\"", order.getChildAt(0).toString());
        assertEquals("parent → object #1", order.getChildAt(1).toString());
        DefaultMutableTreeNode lines = (DefaultMutableTreeNode) order.getChildAt(2);
        assertEquals("[capture truncated]", lines.getChildAt(1).toString());
        assertEquals("[0] = 42", lines.getChildAt(0).getChildAt(0).toString());
    }
}
