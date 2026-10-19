package com.github.redebug.plugin;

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
final class CallGraphCanvas extends JPanel {
    private static final int WIDTH = 210;
    private static final int HEIGHT = 54;
    private final Map<Long, Rectangle2D.Double> bounds = new LinkedHashMap<Long, Rectangle2D.Double>();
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
        setBackground(new Color(0xF7F8FA));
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

    void setSelectionListener(Consumer<CallNode> selection) { this.selection = selection; }
    void setTrace(RequestTrace trace) {
        this.trace = trace; selected = 0L; collapsed.clear();
        relayout();
    }

    private void relayout() {
        bounds.clear();
        java.util.Deque<long[]> pending = new java.util.ArrayDeque<>();
        java.util.List<CallNode> roots = trace.roots();
        for (int i = roots.size() - 1; i >= 0; i--) pending.push(new long[]{roots.get(i).callId, 0});
        while (!pending.isEmpty() && bounds.size() < 2000) {
            long[] item = pending.pop();
            CallNode node = trace.calls.get(item[0]);
            if (node == null || bounds.containsKey(node.callId)) continue;
            bounds.put(node.callId, new Rectangle2D.Double(item[1] * 250, bounds.size() * 82, WIDTH, HEIGHT));
            if (!collapsed.contains(node.callId)) {
                for (int i = node.children.size() - 1; i >= 0; i--) pending.push(new long[]{node.children.get(i), item[1] + 1});
            }
        }
        setToolTipText(trace.calls.size() > 2000 ? "Graph limited to 2000 calls; use the history timeline for all snapshots" : null);
        setPreferredSize(new Dimension(900, Math.max(500, bounds.size() * 82 + 80)));
        revalidate(); repaint();
    }

    void select(long callId) { selected = callId; repaint(); }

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
        for (Long id : bounds.keySet()) {
            CallNode call = trace.calls.get(id);
            Rectangle2D child = bounds.get(call.callId);
            Rectangle2D parent = bounds.get(call.parentCallId);
            if (child != null && parent != null) {
                g.setColor(new Color(0x8892A0));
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
        for (Long id : bounds.keySet()) {
            CallNode call = trace.calls.get(id);
            Rectangle2D.Double box = bounds.get(call.callId);
            if (box == null) continue;
            g.setColor(call.failed ? new Color(0xFFF0F0) : call.callId == selected ? new Color(0xDDEBFF) : Color.WHITE);
            g.fillRoundRect((int) box.x, (int) box.y, WIDTH, HEIGHT, 12, 12);
            g.setColor(call.failed ? new Color(0xD04444) : call.callId == selected ? new Color(0x3478C9) : new Color(0x687386));
            g.drawRoundRect((int) box.x, (int) box.y, WIDTH, HEIGHT, 12, 12);
            g.setColor(new Color(0x20242B));
            String label = call.label();
            if (metrics.stringWidth(label) > WIDTH - 18) label = label.substring(0, Math.max(4, label.length() - 8)) + "…";
            g.drawString(label, (int) box.x + 9, (int) box.y + 21);
            g.setColor(new Color(0x6C7480));
            g.drawString(String.format("%.3f ms · %s", call.durationNanos / 1_000_000d, call.threadName),
                (int) box.x + 9, (int) box.y + 42);
        }
        g.dispose();
    }
}
