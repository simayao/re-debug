package com.github.redebug.webstorm;

import com.intellij.openapi.options.SettingsEditor;
import com.intellij.util.ui.FormBuilder;

import javax.swing.*;

/** Minimal editor: the npm script name to run. */
final class NpmScriptSettingsEditor extends SettingsEditor<NpmScriptRunConfiguration> {
    private final JTextField script = new JTextField(20);

    @Override protected JComponent createEditor() {
        return new FormBuilder().addLabeledComponent("npm script", script).getPanel();
    }

    @Override protected void resetEditorFrom(NpmScriptRunConfiguration configuration) {
        script.setText(configuration.script());
    }

    @Override protected void applyEditorTo(NpmScriptRunConfiguration configuration) {
        configuration.setScript(script.getText().trim());
    }
}
