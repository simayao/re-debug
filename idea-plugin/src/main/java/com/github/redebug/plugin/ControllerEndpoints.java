package com.github.redebug.plugin;

import com.intellij.psi.*;
import java.util.*;

/** Conservative Spring MVC discovery; unresolved mappings are left for manual entry. */
final class ControllerEndpoints {
    record Endpoint(String method, String path) {
        @Override public String toString() { return method + " " + path; }
    }
    private static final String SPRING = "org.springframework.web.bind.annotation.";

    static List<Endpoint> find(PsiMethod method) {
        PsiClass owner = method.getContainingClass();
        if (owner == null) return List.of();
        List<Endpoint> result = new ArrayList<>();
        List<String> prefixes = List.of("");
        PsiAnnotation parent = owner.getModifierList() == null ? null
            : owner.getModifierList().findAnnotation(SPRING + "RequestMapping");
        if (parent != null) prefixes = paths(parent);
        for (PsiAnnotation annotation : method.getModifierList().getAnnotations()) {
            String name = annotation.getQualifiedName();
            if (name == null || !name.startsWith(SPRING)) continue;
            String shortName = name.substring(SPRING.length());
            List<String> verbs = switch (shortName) {
                case "GetMapping" -> List.of("GET");
                case "PostMapping" -> List.of("POST");
                case "PutMapping" -> List.of("PUT");
                case "PatchMapping" -> List.of("PATCH");
                case "DeleteMapping" -> List.of("DELETE");
                case "RequestMapping" -> methods(annotation);
                default -> List.of();
            };
            for (String verb : verbs) for (String prefix : prefixes)
                for (String path : paths(annotation)) result.add(new Endpoint(verb, join(prefix, path)));
        }
        return result.stream().distinct().toList();
    }

    private static List<String> methods(PsiAnnotation annotation) {
        PsiAnnotationMemberValue value = annotation.findDeclaredAttributeValue("method");
        if (value == null) return List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
        List<String> result = new ArrayList<>();
        for (PsiAnnotationMemberValue item : values(value)) {
            if (item instanceof PsiReferenceExpression reference && reference.resolve() instanceof PsiEnumConstant constant)
                result.add(constant.getName());
        }
        return result;
    }

    private static List<String> paths(PsiAnnotation annotation) {
        PsiAnnotationMemberValue value = annotation.findDeclaredAttributeValue("path");
        if (value == null) value = annotation.findDeclaredAttributeValue("value");
        if (value == null) return List.of("");
        List<String> result = new ArrayList<>();
        for (PsiAnnotationMemberValue item : values(value)) {
            Object constant = JavaPsiFacade.getInstance(annotation.getProject()).getConstantEvaluationHelper()
                .computeConstantExpression(item);
            if (constant instanceof String text && !text.contains("${") && !text.contains("#{")) result.add(text);
        }
        return result;
    }

    private static PsiAnnotationMemberValue[] values(PsiAnnotationMemberValue value) {
        return value instanceof PsiArrayInitializerMemberValue array ? array.getInitializers()
            : new PsiAnnotationMemberValue[]{value};
    }

    static String join(String prefix, String path) {
        String left = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        String right = path.startsWith("/") ? path : "/" + path;
        String joined = left + right;
        return joined.startsWith("/") ? joined : "/" + joined;
    }
}
