package com.github.redebug.plugin;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Local recording library owns filtering, selection and cancellable incremental refresh. */
final class RecordingLibraryPanel extends JPanel implements AutoCloseable {
    private final Runnable selectionChanged, refreshed;
    private final Consumer<ReDebugBundle.Presentation> status;
    private final Consumer<String> errors;
    private boolean closed;
    private final DefaultListModel<RecordingSummary> recordings = new DefaultListModel<RecordingSummary>();
    private final JList<RecordingSummary> recordingList = new JList<RecordingSummary>(recordings);
    private long refreshVersion;
    private final RecordingSummaryCache summaryCache = new RecordingSummaryCache();
    private SwingWorker<RecordingSummaryCache.Scan, Void> refreshTask;
    private boolean updatingRecordings;
    private final javax.swing.Timer searchTimer = new javax.swing.Timer(180, event -> filterRecordings());
    private final com.intellij.ui.components.JBTextField search = new com.intellij.ui.components.JBTextField();
    private final JLabel recordingCount = ReDebugUi.hint("Local recordings");
    private final JLabel emptyTitle = ReDebugBundle.label("No recordings yet");
    private final JLabel emptyHelp = ReDebugUi.hint("Enable the recorder in Settings, then start your application.");
    private final CardLayout listCards = new CardLayout();
    private final JPanel listBody = new JPanel(listCards);
    private List<RecordingSummaryCache.Failure> unreadableRecordings = List.of();
    private final JButton unreadable = new JButton();
    private List<RecordingSummary> allRecordings = List.of();

    RecordingLibraryPanel(Runnable selectionChanged, Consumer<ReDebugBundle.Presentation> status,
                          Consumer<String> errors, Runnable refreshed) {
        super(new BorderLayout());
        this.selectionChanged = selectionChanged; this.status = status; this.errors = errors; this.refreshed = refreshed;
        searchTimer.setRepeats(false);
        recordingList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        recordingList.setCellRenderer(new RecordingListCellRenderer());
        recordingList.setFixedCellHeight(64);
        recordingList.setFixedCellWidth(230);
        ReDebugBundle.accessible(recordingList, "Local recordings");
        recordingList.addListSelectionListener(event -> { if (!updatingRecordings && !event.getValueIsAdjusting()) selectionChanged.run(); });
        ReDebugBundle.placeholder(search, "Search recordings…");
        ReDebugBundle.tooltip(search, "Filter local recordings by method, URL, date or recording ID");
        ReDebugBundle.accessible(search, "Search recordings");
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent event) { searchTimer.restart(); }
            public void removeUpdate(DocumentEvent event) { searchTimer.restart(); }
            public void changedUpdate(DocumentEvent event) { searchTimer.restart(); }
        });
        JPanel libraryHeader = new JPanel(new BorderLayout(0, 6));
        libraryHeader.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        libraryHeader.add(recordingCount, BorderLayout.NORTH); libraryHeader.add(search, BorderLayout.CENTER);
        unreadable.setVisible(false);
        unreadable.addActionListener(event -> {
            StringBuilder message = new StringBuilder(ReDebugBundle.message("These recordings could not be read. Refresh after the files are repaired or writing finishes."));
            for (var failure : unreadableRecordings)
                message.append("\n\n").append(failure.directory()).append("\n").append(failure.reason());
            JTextArea reasons = new JTextArea(message.toString(), 16, 70);
            ReDebugUi.readOnly(reasons); reasons.setLineWrap(true); reasons.setWrapStyleWord(true); reasons.setCaretPosition(0);
            javax.swing.JOptionPane.showMessageDialog(this, ReDebugUi.scroll(reasons),
                ReDebugBundle.message("Unreadable recordings"), javax.swing.JOptionPane.WARNING_MESSAGE);
        });
        libraryHeader.add(unreadable, BorderLayout.SOUTH);
        listBody.add(ReDebugUi.scroll(recordingList), "list");
        JPanel empty = new JPanel(new java.awt.GridBagLayout());
        JPanel message = new JPanel(); message.setLayout(new javax.swing.BoxLayout(message, javax.swing.BoxLayout.Y_AXIS));
        message.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        emptyTitle.setFont(emptyTitle.getFont().deriveFont(java.awt.Font.BOLD));
        message.add(emptyTitle); message.add(javax.swing.Box.createVerticalStrut(8)); message.add(emptyHelp);
        empty.add(message); listBody.add(empty, "empty");
        add(libraryHeader, BorderLayout.NORTH); add(listBody, BorderLayout.CENTER);
        setMinimumSize(new Dimension(150, 95));

    }

    RecordingSummary selected() { return recordingList.getSelectedValue(); }
    List<Path> selectedDirectories() {
        return recordingList.getSelectedValuesList().stream().map(value -> value.directory).toList();
    }
    void search(String query) { search.setText(query); }

    void refresh(Path directory, boolean selectNew) {
        if (closed) return;
        long version = ++refreshVersion;
        if (refreshTask != null) refreshTask.cancel(true);
        status.accept(ReDebugBundle.term("Loading recordings..."));
        refreshTask = new SwingWorker<>() {
            @Override protected RecordingSummaryCache.Scan doInBackground() throws Exception { return summaryCache.scan(directory); }
            @Override protected void done() {
                if (closed || isCancelled() || version != refreshVersion) return;
                refreshTask = null;
                try {
                    var scan = get();
                    RecordingSummary preferred = selected();
                    if (selectNew) {
                        java.util.Set<Path> known = allRecordings.stream().map(summary -> summary.directory)
                            .collect(java.util.stream.Collectors.toSet());
                        preferred = scan.recordings().stream().filter(summary -> !known.contains(summary.directory)).findFirst()
                            .orElse(scan.recordings().isEmpty() ? null : scan.recordings().get(0));
                        search.setText("");
                    }
                    allRecordings = scan.recordings();
                    unreadableRecordings = scan.failures();
                    ReDebugBundle.text(unreadable, "Unreadable recordings: %s", unreadableRecordings.size());
                    unreadable.setVisible(!unreadableRecordings.isEmpty());
                    searchTimer.stop();
                    filterRecordings(preferred);
                    refreshed.run();
                    status.accept(ReDebugBundle.term("%s recording(s)", recordings.size()));
                } catch (Exception failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    if (!(cause instanceof InterruptedException) && !(cause instanceof java.util.concurrent.CancellationException))
                        errors.accept(cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        };
        refreshTask.execute();
    }

    private void filterRecordings() { filterRecordings(recordingList.getSelectedValue()); }

    private void filterRecordings(RecordingSummary selected) {
        String query = search.getText().trim().toLowerCase(java.util.Locale.ROOT);
        java.util.Set<Path> selectedPaths = new java.util.HashSet<>(selectedDirectories());
        if (selected != null && !selectedPaths.contains(selected.directory)) selectedPaths.clear();
        updatingRecordings = true;
        try {
            recordings.clear();
            int selectedIndex = -1;
            List<RecordingSummary> filtered = new ArrayList<>();
            for (RecordingSummary summary : allRecordings) {
                if (!query.isEmpty() && !(summary + " " + summary.directory.getFileName()).toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
                if (selected != null && selected.directory.equals(summary.directory)) selectedIndex = filtered.size();
                filtered.add(summary);
            }
            recordings.addAll(filtered);
            if (query.isEmpty()) ReDebugBundle.text(recordingCount, "%s local recordings", allRecordings.size());
            else ReDebugBundle.text(recordingCount, "%s of %s recordings", recordings.size(), allRecordings.size());
            listCards.show(listBody, recordings.isEmpty() ? "empty" : "list");
            ReDebugBundle.text(emptyTitle, query.isEmpty() ? "No recordings yet" : "No matching recordings");
            ReDebugBundle.text(emptyHelp, query.isEmpty() ? "Enable the recorder in Settings, then start your application." : "Try a different method, URL, date or recording ID.");
            if (!recordings.isEmpty()) {
                recordingList.setSelectedIndex(selectedIndex < 0 ? 0 : selectedIndex);
                for (int i = 0; i < recordings.size(); i++)
                    if (selectedPaths.contains(recordings.get(i).directory)) recordingList.addSelectionInterval(i, i);
            }
        } finally { updatingRecordings = false; }
        selectionChanged.run();
    }

    @Override public void close() {
        closed = true; refreshVersion++; searchTimer.stop();
        if (refreshTask != null) { refreshTask.cancel(true); refreshTask = null; }
    }
}
