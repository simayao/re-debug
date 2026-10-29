package com.github.redebug.plugin;

import com.intellij.ui.JBColor;
import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** Native, storage-agnostic dynamic call graph canvas. */
final class CallGraphCanvas extends JPanel implements AutoCloseable {
    private static final int WIDTH = 210;
    private static final int HEIGHT = 54;
    private Map<Long, Rectangle2D.Double> bounds = java.util.Collections.emptyMap();
    private java.util.List<Long> rows = java.util.List.of();
    private final java.util.concurrent.atomic.AtomicLong layoutVersion = new java.util.concurrent.atomic.AtomicLong();
    private final Set<Long> collapsed = new HashSet<Long>();
    private RequestTrace trace;
    private Consumer<CallNode> selection = ignored -> {};
    private long selected;
    private double zoom = 1.0;
    private double translateX = 24;
    private double translateY = 24;
    private Point drag;

    CallGraphCanvas() {
        setOpaque(true);
        setBackground(new JBColor(0xF7F8FA, 0x25262A));
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { drag = event.getPoint(); }
            @Override public void mouseDragged(MouseEvent event) {
                translateX += event.getX() - drag.x; translateY += event.getY() - drag.y;
                drag = event.getPoint(); repaint();
            }
            @Override public void mouseClicked(MouseEvent event) {
                Point model = toModel(event.getPoint());
                for (Map.Entry<Long, Rectangle2D.Double> entry : bounds.entrySet()) {
                    if (entry.getValue().contains(model)) {
                        selected = entry.getKey();
                        if (event.getClickCount() == 2) {
                            if (!collapsed.add(selected)) collapsed.remove(selected);
                            relayout();
                        }
                        repaint(); selection.accept(trace.calls.get(selected)); return;
                    }
                }
            }
            @Override public void mouseWheelMoved(MouseWheelEvent event) {
                zoom = Math.max(0.25, Math.min(3.0, zoom * (event.getWheelRotation() < 0 ? 1.12 : 0.89)));
                repaint();
            }
        };
        addMouseListener(mouse); addMouseMotionListener(mouse); addMouseWheelListener(mouse);
    }

    int displayedCalls() { return bounds.size(); }

    void setSelectionListener(Consumer<CallNode> selection) { this.selection = selection; }
    void setTrace(RequestTrace trace) {
        this.trace = trace; selected = 0L; collapsed.clear();
        relayout();
    }

    private void relayout() {
        long version = layoutVersion.incrementAndGet();
        RequestTrace captured = trace;
        Set<Long> hidden = Set.copyOf(collapsed);
        bounds = java.util.Collections.emptyMap(); rows = java.util.List.of(); repaint();
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            Map<Long, Rectangle2D.Double> result = new LinkedHashMap<>();
            java.util.Deque<long[]> pending = new java.util.ArrayDeque<>();
            java.util.List<CallNode> roots = captured.roots();
            for (int i = roots.size() - 1; i >= 0; i--) pending.push(new long[]{roots.get(i).callId, 0});
            while (!pending.isEmpty()) {
                if (layoutVersion.get() != version) return null;
                long[] item = pending.pop();
                CallNode node = captured.calls.get(item[0]);
                if (node == null || result.containsKey(node.callId)) continue;
                result.put(node.callId, new Rectangle2D.Double(item[1] * 250d, result.size() * 82d, WIDTH, HEIGHT));
                if (!hidden.contains(node.callId)) {
                    for (int i = node.children.size() - 1; i >= 0; i--) pending.push(new long[]{node.children.get(i), item[1] + 1});
                }
            }
            return result;
        }).thenAccept(result -> javax.swing.SwingUtilities.invokeLater(() -> {
            if (result == null || layoutVersion.get() != version) return;
            bounds = result; rows = java.util.List.copyOf(result.keySet());
            ReDebugBundle.tooltip(this, null);
            double width = 900;
            for (Rectangle2D box : result.values()) width = Math.max(width, box.getMaxX() + 80);
            setPreferredSize(new Dimension((int) Math.min(Integer.MAX_VALUE, width), Math.max(500, rows.size() * 82 + 80)));
            revalidate(); revealSelected(); repaint();
        }));
    }

    void select(long callId) {
        selected = callId;
        boolean expanded = false;
        if (trace != null) {
            CallNode call = trace.calls.get(callId);
            Set<Long> visited = new HashSet<>();
            while (call != null && visited.add(call.callId)) {
                expanded |= collapsed.remove(call.parentCallId);
                call = trace.calls.get(call.parentCallId);
            }
        }
        if (expanded) relayout(); else revealSelected();
        repaint();
    }

    private void revealSelected() {
        Rectangle2D box = bounds.get(selected);
        if (box == null) return;
        java.awt.Rectangle view = getVisibleRect();
        double x = box.getCenterX() * zoom + translateX, y = box.getCenterY() * zoom + translateY;
        if (!view.contains(x, y)) {
            translateX += view.getCenterX() - x; translateY += view.getCenterY() - y;
        }
    }

    @Override public void close() { layoutVersion.incrementAndGet(); bounds = java.util.Map.of(); rows = java.util.List.of(); }

    void fit() { zoom = 1.0; translateX = 24; translateY = 24; repaint(); }

    private Point toModel(Point point) {
        return new Point((int) ((point.x - translateX) / zoom), (int) ((point.y - translateY) / zoom));
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (trace == null) return;
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.transform(new AffineTransform(zoom, 0, 0, zoom, translateX, translateY));
        g.setStroke(new BasicStroke(1.4f));
        Rectangle2D viewport = g.getClipBounds();
        if (viewport == null) viewport = new Rectangle2D.Double(-translateX / zoom, -translateY / zoom, getWidth() / zoom, getHeight() / zoom);
        int first = Math.max(0, (int) Math.floor((viewport.getMinY() - HEIGHT) / 82d));
        int last = Math.min(rows.size(), Math.max(first, (int) Math.ceil(viewport.getMaxY() / 82d) + 1));
        Set<Long> edges = new java.util.LinkedHashSet<>();
        for (int row = first; row < last; row++) {
            long id = rows.get(row); edges.add(id);
            CallNode node = trace.calls.get(id);
            if (node != null && !collapsed.contains(id)) edges.addAll(node.children);
        }
        for (Long id : edges) {
            CallNode call = trace.calls.get(id);
            if (call == null) continue;
            Rectangle2D child = bounds.get(call.callId);
            Rectangle2D parent = bounds.get(call.parentCallId);
            if (child != null && parent != null) {
                g.setColor(new JBColor(0x8892A0, 0x6F737A));
                CallNode parentCall = trace.calls.get(call.parentCallId);
                if (parentCall != null && !parentCall.sameThread(call)) {
                    g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                        10f, new float[] { 6f, 5f }, 0f));
                } else g.setStroke(new BasicStroke(1.4f));
                g.drawLine((int) parent.getMaxX(), (int) parent.getCenterY(),
                    (int) child.getMinX(), (int) child.getCenterY());
            }
        }
        FontMetrics metrics = g.getFontMetrics();
        for (int row = first; row < last; row++) {
            Long id = rows.get(row);
            CallNode call = trace.calls.get(id);
            Rectangle2D.Double box = bounds.get(call.callId);
            if (box == null || !box.intersects(viewport)) continue;
            g.setColor(call.failed ? new JBColor(0xFFF0F0, 0x492B2E)
                : call.callId == selected ? new JBColor(0xDDEBFF, 0x2D466B) : new JBColor(0xFFFFFF, 0x303238));
            g.fillRoundRect((int) box.x, (int) box.y, WIDTH, HEIGHT, 12, 12);
            g.setColor(call.failed ? new JBColor(0xD04444, 0xE88080)
                : call.callId == selected ? new JBColor(0x3478C9, 0x81AEF3) : new JBColor(0x687386, 0x747981));
            g.drawRoundRect((int) box.x, (int) box.y, WIDTH, HEIGHT, 12, 12);
            g.setColor(new JBColor(0x20242B, 0xDFE1E5));
            String label = elide(call.label(), metrics, WIDTH - 18);
            g.drawString(label, (int) box.x + 9, (int) box.y + 21);
            g.setColor(new JBColor(0x6C7480, 0xA6ABB3));
            g.drawString(elide(String.format("%.3f ms · %s", call.durationNanos / 1_000_000d, call.threadName), metrics, WIDTH - 18),
                (int) box.x + 9, (int) box.y + 42);
        }
        g.dispose();
    }

    private static String elide(String text, FontMetrics metrics, int width) {
        if (metrics.stringWidth(text) <= width) return text;
        int end = text.length();
        while (end > 0 && metrics.stringWidth(text.substring(0, end) + "…") > width) end--;
        return text.substring(0, end) + "…";
    }
}
