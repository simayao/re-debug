package com.github.redebug.plugin;

import com.intellij.icons.AllIcons;
import com.intellij.ui.JBColor;
import javax.swing.*;
import java.awt.*;

/** CALL_THROW has no snapshot of its own: highlight only its last captured state in the timeline. */
final class ExceptionFramePresentation {
    private ExceptionFramePresentation() {}

    static boolean isExceptionFrame(HistoryIndex index, FrameSnapshot frame) {
        if (index == null || frame == null || !frame.metadataAvailable) return false;
        CallNode call = index.trace.calls.get(frame.callId);
        if (call == null || !call.failed) return false;
        // Legacy recordings may carry the failure outcome without an event sequence.
        FrameSnapshot last = index.atOrBefore(call.callId, call.endSequence > 0 ? call.endSequence : Long.MAX_VALUE);
        return last != null && last.metadataAvailable && last.snapshotId == frame.snapshotId;
    }

    static String details(CallNode call) {
        if (call == null || !call.failed) return "";
        String message = call.failureMessage == null || call.failureMessage.isBlank()
            ? ReDebugBundle.message("Exception details were not recorded") : call.failureMessage;
        return message.length() > 1000 ? message.substring(0, 1000) + "…" : message;
    }

    static void decorate(JLabel label, boolean failure, boolean selected, CallNode call) {
        label.setIcon(failure ? AllIcons.General.Error : null);
        label.setFont(label.getFont().deriveFont(failure ? Font.BOLD : Font.PLAIN));
        label.setToolTipText(failure ? ReDebugBundle.message("Call ended with exception: %s", details(call))
            + " · " + ReDebugBundle.message("Captured variables may precede the exception; the exact throw line is not recorded.") : null);
        if (failure && !selected) {
            label.setForeground(new JBColor(new Color(170, 35, 35), new Color(255, 140, 140)));
            label.setBackground(new JBColor(new Color(255, 235, 235), new Color(79, 39, 43)));
            label.setOpaque(true);
        }
    }
}
