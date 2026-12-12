package com.github.redebug.plugin;

import com.intellij.codeInsight.daemon.*;
import com.intellij.icons.AllIcons;
import com.intellij.psi.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class ControllerRequestLineMarker implements LineMarkerProvider {
    @Override public @Nullable LineMarkerInfo<?> getLineMarkerInfo(@NotNull PsiElement element) {
        if (!(element instanceof PsiIdentifier) || !(element.getParent() instanceof PsiMethod method)
            || method.getNameIdentifier() != element) return null;
        var endpoints = ControllerEndpoints.find(method);
        if (endpoints.isEmpty()) return null;
        return new LineMarkerInfo<>(element, element.getTextRange(), AllIcons.Actions.Execute,
            ignored -> ReDebugBundle.message("ReDebug · Invoke HTTP endpoint"), (event, ignored) ->
                new ControllerRequestDialog(element.getProject(), endpoints, com.intellij.openapi.module.ModuleUtilCore.findModuleForPsiElement(element)).show(),
            com.intellij.openapi.editor.markup.GutterIconRenderer.Alignment.RIGHT,
            () -> ReDebugBundle.message("ReDebug HTTP"));
    }
}
