package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;
import java.net.URI;

/** Fixed-height rows keep long URLs readable without measuring a large recording list. */
final class RecordingListCellRenderer extends JPanel implements ListCellRenderer<RecordingSummary> {
    private final JLabel request = new JLabel(), response = new JLabel(), time = new JLabel();

    RecordingListCellRenderer() {
        super(new BorderLayout(8, 5));
        setBorder(BorderFactory.createEmptyBorder(9, 10, 9, 10));
        JPanel text = new JPanel(new BorderLayout(0, 4));
        text.setOpaque(false);
        request.setFont(request.getFont().deriveFont(Font.BOLD));
        text.add(request, BorderLayout.NORTH); text.add(time, BorderLayout.SOUTH);
        add(text, BorderLayout.CENTER); add(response, BorderLayout.EAST);
    }

    @Override public void doLayout() {
        super.doLayout();
        // Renderers are painted off hierarchy; lay out the nested two-line block too.
        for (Component child : getComponents()) if (child instanceof Container container) container.doLayout();
    }

    @Override public void paint(Graphics graphics) {
        doLayout();
        super.paint(graphics);
    }

    @Override public Component getListCellRendererComponent(JList<? extends RecordingSummary> list, RecordingSummary value,
                                                            int index, boolean selected, boolean focus) {
        String path = value.url();
        try {
            String parsed = URI.create(path).getRawPath();
            if (parsed != null && !parsed.isEmpty()) path = parsed;
        } catch (IllegalArgumentException ignored) { /* Preserve malformed historical URLs as text. */ }
        request.setText((value.pinned ? "★ " : "") + value.method() + "  " + path);
        String started = value.metadata.getProperty("started.at", value.directory.getFileName().toString());
        time.setText((value.metadata.getProperty("service.name") == null ? ReDebugBundle.message("Unknown service") : value.serviceName()) + " · " + started.replace('T', ' ') + duration(value));
        response.setText(value.metadata.getProperty("response.status", "—"));
        Color foreground = selected ? list.getSelectionForeground() : list.getForeground();
        setBackground(selected ? list.getSelectionBackground() : list.getBackground());
        request.setForeground(foreground); response.setForeground(foreground);
        javax.swing.border.Border focusBorder = focus ? UIManager.getBorder("List.focusCellHighlightBorder") : null;
        setBorder(BorderFactory.createCompoundBorder(focusBorder, BorderFactory.createEmptyBorder(9, 10, 9, 10)));
        Color muted = ReDebugUi.mutedForeground();
        time.setForeground(selected || muted == null ? foreground : muted);
        setToolTipText(value.toString());
        getAccessibleContext().setAccessibleName(value.toString());
        return this;
    }

    private static String duration(RecordingSummary value) {
        try { return String.format(java.util.Locale.ROOT, " · %.1f ms", Long.parseLong(value.metadata.getProperty("duration.nanos")) / 1_000_000d); }
        catch (NumberFormatException ignored) { return ""; }
    }
}
