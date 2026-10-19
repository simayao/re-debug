package com.github.redebug.plugin;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.search.GlobalSearchScope;

/** Resolves recorded JVM identities to current project source with explicit fallbacks. */
final class SourceResolver implements HistoryDebugPanel.SourceNavigation {
    private com.intellij.openapi.editor.markup.RangeHighlighter historicalMarker;
    private long navigationVersion;
    private final Project project;
    SourceResolver(Project project) { this.project = project; }

    @Override public void clear() {
        navigationVersion++;
        if (historicalMarker != null) { historicalMarker.dispose(); historicalMarker = null; }
    }

    @Override public void navigate(CallNode call, int line, java.util.function.Consumer<String> result) {
        long version = ++navigationVersion;
        // SwingWorker.done runs on Swing's EDT but is not an IntelliJ write-safe context.
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed() || version != navigationVersion) return;
            try { result.accept(navigate(call, line)); }
            catch (RuntimeException unavailable) { result.accept("Source navigation unavailable; recorded data remains readable"); }
        }, com.intellij.openapi.application.ModalityState.NON_MODAL);
    }

    @Override public String navigate(CallNode call, int line) {
        clear();
        if (com.intellij.openapi.project.DumbService.isDumb(project)) return "Source indexing in progress; recorded variables remain available";
        PsiClass type = JavaPsiFacade.getInstance(project).findClass(call.className,
            GlobalSearchScope.allScope(project));
        if (type == null && call.className.contains("$")) type = JavaPsiFacade.getInstance(project)
            .findClass(call.className.replace('$', '.'), GlobalSearchScope.allScope(project));
        if (type == null) return "Source class not found: " + call.className;
        PsiMethod method = null;
        PsiMethod[] candidates = "<init>".equals(call.methodName) ? type.getConstructors()
            : type.findMethodsByName(call.methodName, false);
        for (PsiMethod candidate : candidates) {
            if (call.descriptor.equals(descriptor(candidate))) { method = candidate; break; }
        }
        PsiFile file = type.getContainingFile();
        if (file == null || file.getVirtualFile() == null) return "No source file for " + call.className;
        com.intellij.psi.PsiElement declaration = method == null ? type : method.getNavigationElement();
        int offset = declaration.getTextOffset();
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        boolean exactLine = false;
        if (line > 0 && document != null && line <= document.getLineCount()) {
            int recordedOffset = document.getLineStartOffset(line - 1);
            int recordedEnd = document.getLineEndOffset(line - 1);
            if (method != null && declaration.getTextRange() != null
                && declaration.getTextRange().getStartOffset() <= recordedEnd
                && declaration.getTextRange().getEndOffset() > recordedOffset) {
                offset = Math.max(recordedOffset, declaration.getTextOffset());
                exactLine = true;
            }
        }
        OpenFileDescriptor location = new OpenFileDescriptor(project, file.getVirtualFile(), offset);
        com.intellij.openapi.editor.Editor editor = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
            .openTextEditor(location, false);
        if (editor != null && exactLine) {
            com.intellij.openapi.editor.markup.TextAttributes attributes = new com.intellij.openapi.editor.markup.TextAttributes();
            attributes.setEffectColor(new com.intellij.ui.JBColor(0x947300, 0xD0AD50));
            attributes.setEffectType(com.intellij.openapi.editor.markup.EffectType.BOXED);
            historicalMarker = editor.getMarkupModel().addLineHighlighter(line - 1,
                com.intellij.openapi.editor.markup.HighlighterLayer.ADDITIONAL_SYNTAX, attributes);
            historicalMarker.setErrorStripeTooltip("ReDebug historical position · read-only · source version unverified");
        }
        return method == null ? ("<init>".equals(call.methodName)
                ? "Constructor source unavailable or implicit; opened class" : "Method overload not found; opened class")
            : exactLine ? "Opened recorded line " + line
            : line > 0 ? "Recorded line no longer belongs to the method; opened declaration"
            : "Opened method declaration";
    }

    private static String descriptor(PsiMethod method) {
        StringBuilder value = new StringBuilder("(");
        for (com.intellij.psi.PsiParameter parameter : method.getParameterList().getParameters()) {
            value.append(descriptor(parameter.getType()));
        }
        return value.append(')').append(descriptor(method.getReturnType())).toString();
    }

    private static String binaryName(PsiClass type) {
        PsiClass outer = type.getContainingClass();
        return outer == null ? type.getQualifiedName() : binaryName(outer) + "$" + type.getName();
    }

    private static String descriptor(PsiType type) {
        if (type == null || PsiType.VOID.equals(type)) return "V";
        if (PsiType.BOOLEAN.equals(type)) return "Z";
        if (PsiType.BYTE.equals(type)) return "B";
        if (PsiType.CHAR.equals(type)) return "C";
        if (PsiType.SHORT.equals(type)) return "S";
        if (PsiType.INT.equals(type)) return "I";
        if (PsiType.LONG.equals(type)) return "J";
        if (PsiType.FLOAT.equals(type)) return "F";
        if (PsiType.DOUBLE.equals(type)) return "D";
        if (type instanceof PsiArrayType) return "[" + descriptor(((PsiArrayType) type).getComponentType());
        if (type instanceof PsiClassType) {
            PsiClass resolved = ((PsiClassType) type).resolve();
            String name = resolved == null ? type.getCanonicalText() : binaryName(resolved);
            return "L" + (name == null ? "java.lang.Object" : name).replace('.', '/') + ";";
        }
        return "Ljava/lang/Object;";
    }
}
