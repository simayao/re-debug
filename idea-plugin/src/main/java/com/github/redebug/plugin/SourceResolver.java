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
    private volatile long navigationVersion;
    private final Project project;
    SourceResolver(Project project) { this.project = project; }

    @Override public void clear() {
        navigationVersion++;
        if (historicalMarker != null) { historicalMarker.dispose(); historicalMarker = null; }
    }

    @Override public void navigate(CallNode call, int line, java.util.function.Consumer<String> result) {
        long version = ++navigationVersion;
        // Both viewers resolve indexed PSI in the background; only editor opening runs on EDT.
        com.intellij.openapi.application.ReadAction.nonBlocking(() -> resolveSafely(call, line))
            .coalesceBy(this)
            .expireWhen(() -> project.isDisposed() || version != navigationVersion)
            .finishOnUiThread(com.intellij.openapi.application.ModalityState.NON_MODAL, location -> {
                if (project.isDisposed() || version != navigationVersion) return;
                try { result.accept(open(location, line)); }
                catch (RuntimeException unavailable) { result.accept("Source navigation unavailable; recorded data remains readable"); }
            }).submit(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService());
    }

    @Override public String navigate(CallNode call, int line) {
        return open(resolveSafely(call, line), line);
    }

    private String open(Location resolved, int line) {
        clear();
        if (resolved.descriptor() == null) return resolved.message();
        OpenFileDescriptor location = resolved.descriptor();
        com.intellij.openapi.editor.Editor editor = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
            .openTextEditor(location, false);
        if (editor != null && resolved.exactLine()) {
            com.intellij.openapi.editor.markup.TextAttributes attributes = new com.intellij.openapi.editor.markup.TextAttributes();
            attributes.setEffectColor(new com.intellij.ui.JBColor(0x947300, 0xD0AD50));
            attributes.setEffectType(com.intellij.openapi.editor.markup.EffectType.BOXED);
            historicalMarker = editor.getMarkupModel().addLineHighlighter(line - 1,
                com.intellij.openapi.editor.markup.HighlighterLayer.ADDITIONAL_SYNTAX, attributes);
            historicalMarker.setErrorStripeTooltip(ReDebugBundle.message("ReDebug historical position · read-only · source version unverified"));
        }
        return resolved.message();
    }

    /** Pure position resolution: no editor opening or historical marker mutation. Call under a read action. */
    Location resolve(CallNode call, int line) {
        String historicalRoot = RecorderSettings.getInstance(project).data().historicalSourceRoot;
        if (!historicalRoot.isBlank() && !call.sourcePath.isEmpty()) return historicalSource(call, line, historicalRoot);
        return resolveCurrent(call, line);
    }

    Location resolveCurrent(CallNode call, int line) {
        if (com.intellij.openapi.project.DumbService.isDumb(project)) return new Location(null, "Source indexing in progress; recorded variables remain available", false);
        PsiClass type = JavaPsiFacade.getInstance(project).findClass(call.className,
            GlobalSearchScope.allScope(project));
        if (type == null && call.className.contains("$")) type = JavaPsiFacade.getInstance(project)
            .findClass(call.className.replace('$', '.'), GlobalSearchScope.allScope(project));
        if (type == null) return new Location(null, "Source class not found: " + call.className, false);
        PsiMethod method = null;
        PsiMethod[] candidates = "<init>".equals(call.methodName) ? type.getConstructors()
            : type.findMethodsByName(call.methodName, false);
        for (PsiMethod candidate : candidates) {
            if (call.descriptor.equals(descriptor(candidate))) { method = candidate; break; }
        }
        PsiFile file = type.getContainingFile();
        if (file == null || file.getVirtualFile() == null) return new Location(null, "No source file for " + call.className, false);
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
        String message = method == null ? ("<init>".equals(call.methodName)
                ? "Constructor source unavailable or implicit; opened class" : "Method overload not found; opened class")
            : exactLine ? "Opened recorded line " + line
            : line > 0 ? "Recorded line no longer belongs to the method; opened declaration"
            : "Opened method declaration";
        if (!call.sourceHash.isEmpty() && document != null) {
            if (!call.sourceHash.equals(SourceHashCache.hash(document))) {
                exactLine = false; offset = declaration.getTextOffset();
                message = "Source differs from launch checkout; opened declaration. Historical line is unverified.";
            } else message += " · source matches launch checkout (compiled version unverified)";
        }
        return new Location(new OpenFileDescriptor(project, file.getVirtualFile(), offset), message, exactLine);
    }

    record Location(OpenFileDescriptor descriptor, String message, boolean exactLine) {}

    private Location historicalSource(CallNode call, int line, String rootValue) {
        try {
            java.nio.file.Path root = java.nio.file.Path.of(rootValue).toRealPath();
            java.nio.file.Path path = root.resolve(call.sourcePath).normalize();
            if (!path.startsWith(root) || !path.toRealPath().startsWith(root))
                return new Location(null, "Recorded source path escapes the selected checkout", false);
            com.intellij.openapi.vfs.VirtualFile file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(path.toString());
            if (file == null) return new Location(null, "Historical source file unavailable in selected checkout", false);
            Document document = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file);
            if (document == null) return new Location(null, "Historical source document unavailable", false);
            if (call.sourceHash.isEmpty() || !call.sourceHash.equals(SourceHashCache.hash(document)))
                return new Location(new OpenFileDescriptor(project, file, 0), "Selected historical source differs from launch fingerprint; opened file", false);
            boolean exact = line > 0 && line <= document.getLineCount();
            return new Location(new OpenFileDescriptor(project, file, exact ? document.getLineStartOffset(line - 1) : 0),
                "Selected historical source matches launch checkout (compiled version unverified)", exact);
        } catch (java.io.IOException | java.nio.file.InvalidPathException unavailable) {
            return new Location(null, "Historical source file unavailable in selected checkout", false);
        }
    }

    Location resolveSafely(CallNode call, int line) {
        try { return resolve(call, line); }
        catch (com.intellij.openapi.progress.ProcessCanceledException cancelled) { throw cancelled; }
        catch (RuntimeException unavailable) {
            return new Location(null, "Source resolution unavailable; recorded variables remain readable", false);
        }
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
