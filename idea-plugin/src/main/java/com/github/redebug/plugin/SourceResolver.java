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
import com.intellij.psi.PsiPrimitiveType;
import com.intellij.psi.search.GlobalSearchScope;

/** Resolves recorded JVM identities to current project source with explicit fallbacks. */
final class SourceResolver {
    private final Project project;
    SourceResolver(Project project) { this.project = project; }

    String navigate(CallNode call, int line) {
        PsiClass type = JavaPsiFacade.getInstance(project).findClass(call.className,
            GlobalSearchScope.allScope(project));
        if (type == null) return "Source class not found: " + call.className;
        PsiMethod method = null;
        for (PsiMethod candidate : type.findMethodsByName(call.methodName, false)) {
            if (call.descriptor.equals(descriptor(candidate))) { method = candidate; break; }
        }
        PsiFile file = type.getContainingFile();
        if (file == null || file.getVirtualFile() == null) return "No source file for " + call.className;
        int offset = method == null ? type.getTextOffset() : method.getTextOffset();
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        boolean exactLine = false;
        if (line > 0 && document != null && line <= document.getLineCount()) {
            int recordedOffset = document.getLineStartOffset(line - 1);
            if (method != null && method.getTextRange().contains(recordedOffset)) {
                offset = recordedOffset;
                exactLine = true;
            }
        }
        new OpenFileDescriptor(project, file.getVirtualFile(), offset).navigate(true);
        return method == null ? "Method overload not found; opened class"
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
            String name = resolved == null ? type.getCanonicalText() : resolved.getQualifiedName();
            return "L" + (name == null ? "java.lang.Object" : name).replace('.', '/') + ";";
        }
        return "Ljava/lang/Object;";
    }
}
