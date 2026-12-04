package com.github.redebug.standalone;

import com.sun.jdi.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Objects;

/** Read-only expression evaluator; it never invokes code inside the debuggee. */
final class DebugExpression {
    private final String input;
    private final StackFrame frame;
    private int at;
    private boolean skip;
    private DebugExpression(String input, StackFrame frame) { this.input = input; this.frame = frame; }
    static Object evaluate(String input, StackFrame frame) throws IOException {
        if (input == null || input.isBlank() || input.length() > 512) throw new IOException("表达式长度无效");
        DebugExpression parser = new DebugExpression(input, frame);
        Object result = parser.or(); parser.space();
        if (parser.at != input.length()) throw new IOException("表达式中存在不支持的内容");
        return result;
    }
    private Object or() throws IOException {
        Object a = and();
        while (take("||")) {
            boolean outer = skip, shortCircuit = !outer && bool(a); Object b;
            skip = outer || shortCircuit;
            try { b = and(); } finally { skip = outer; }
            a = outer ? null : shortCircuit || bool(b);
        }
        return a;
    }
    private Object and() throws IOException {
        Object a = equality();
        while (take("&&")) {
            boolean outer = skip, shortCircuit = !outer && !bool(a); Object b;
            skip = outer || shortCircuit;
            try { b = equality(); } finally { skip = outer; }
            a = outer ? null : !shortCircuit && bool(b);
        }
        return a;
    }
    private Object equality() throws IOException {
        Object a = compare();
        for (;;) {
            if (take("==")) { Object b = compare(); a = skip ? null : equal(a, b); }
            else if (take("!=")) { Object b = compare(); a = skip ? null : !equal(a, b); }
            else return a;
        }
    }
    private Object compare() throws IOException {
        Object a = sum();
        for (;;) {
            String op;
            if (take(">=")) op = ">="; else if (take("<=")) op = "<=";
            else if (take(">")) op = ">"; else if (take("<")) op = "<"; else return a;
            Object b = sum();
            if (skip) a = null;
            else { int order = numeric(a).compareTo(numeric(b)); a = switch (op) { case ">=" -> order >= 0; case "<=" -> order <= 0; case ">" -> order > 0; default -> order < 0; }; }
        }
    }
    private Object sum() throws IOException {
        Object a = product();
        for (;;) {
            boolean add;
            if (take("+")) add = true; else if (take("-")) add = false; else return a;
            Object b = product(); a = skip ? null : add ? numeric(a).add(numeric(b)) : numeric(a).subtract(numeric(b));
        }
    }
    private Object product() throws IOException {
        Object a = unary();
        for (;;) {
            String op;
            if (take("*")) op = "*"; else if (take("/")) op = "/"; else if (take("%")) op = "%"; else return a;
            Object b = unary();
            if (skip) { a = null; continue; }
            try {
                a = switch (op) { case "*" -> numeric(a).multiply(numeric(b)); case "/" -> numeric(a).divide(numeric(b), java.math.MathContext.DECIMAL128); default -> numeric(a).remainder(numeric(b)); };
            } catch (ArithmeticException invalid) { throw new IOException("除数不能为零", invalid); }
        }
    }
    private Object unary() throws IOException {
        if (take("!")) { Object value = unary(); return skip ? null : !bool(value); }
        if (take("-")) { Object value = unary(); return skip ? null : numeric(value).negate(); }
        if (take("+")) { Object value = unary(); return skip ? null : numeric(value); }
        return primary();
    }
    private Object primary() throws IOException {
        if (take("(")) { Object value = or(); if (!take(")")) throw new IOException("缺少右括号"); return value; }
        space(); int start = at;
        if (at < input.length() && input.charAt(at) == '"') {
            at++; boolean escaped = false;
            while (at < input.length()) { char c = input.charAt(at++); if (c == '"' && !escaped) {
                try { return com.google.gson.JsonParser.parseString(input.substring(start, at)).getAsString(); }
                catch (RuntimeException e) { throw new IOException("无效字符串", e); }
            } if (c == '\\' && !escaped) escaped = true; else escaped = false; }
            throw new IOException("字符串未结束");
        }
        if (at < input.length() && Character.isDigit(input.charAt(at))) {
            while (at < input.length() && (Character.isDigit(input.charAt(at)) || input.charAt(at) == '.')) at++;
            try { return new BigDecimal(input.substring(start, at)); } catch (NumberFormatException e) { throw new IOException("无效数字", e); }
        }
        if (at < input.length() && Character.isJavaIdentifierStart(input.charAt(at))) {
            at++; while (at < input.length() && Character.isJavaIdentifierPart(input.charAt(at))) at++;
            String name = input.substring(start, at);
            if (name.equals("true")) return true;
            if (name.equals("false")) return false;
            if (name.equals("null")) return null;
            if (skip) {
                while (true) {
                    if (take(".")) identifier();
                    else if (take("[")) { or(); if (!take("]")) throw new IOException("缺少右方括号"); }
                    else break;
                }
                return null;
            }
            try {
                Value current;
                if (name.equals("this")) current = frame.thisObject();
                else {
                    LocalVariable variable = frame.visibleVariableByName(name);
                    if (variable == null) throw new IOException("变量不可见：" + name);
                    current = frame.getValue(variable);
                }
                while (true) {
                    if (take(".")) {
                        String fieldName = identifier();
                        if (current instanceof ArrayReference array && fieldName.equals("length")) return BigDecimal.valueOf(array.length());
                        if (!(current instanceof ObjectReference object)) throw new IOException("不能读取空值或基本类型的字段");
                        Field field = object.referenceType().fieldByName(fieldName);
                        if (field == null) throw new IOException("字段不存在：" + fieldName);
                        current = field.isStatic() ? object.referenceType().getValue(field) : object.getValue(field);
                    } else if (take("[")) {
                        Object index = or(); if (!take("]")) throw new IOException("缺少右方括号");
                        if (!(current instanceof ArrayReference array)) throw new IOException("变量不是数组");
                        try { current = array.getValue(numeric(index).intValueExact()); }
                        catch (ArithmeticException | IndexOutOfBoundsException invalid) { throw new IOException("数组下标无效", invalid); }
                    } else break;
                }
                return convert(current);
            } catch (AbsentInformationException e) { throw new IOException("缺少变量调试信息", e); }
        }

        throw new IOException("需要变量或字面量");
    }
    private String identifier() throws IOException {
        space(); int start = at;
        if (at >= input.length() || !Character.isJavaIdentifierStart(input.charAt(at))) throw new IOException("需要字段名");
        at++; while (at < input.length() && Character.isJavaIdentifierPart(input.charAt(at))) at++;
        return input.substring(start, at);
    }
    private static Object convert(Value value) throws IOException {
        if (value == null) return null;
        if (value instanceof StringReference string) return string.value();
        if (value instanceof BooleanValue bool) return bool.value();
        if (value instanceof CharValue ch) return String.valueOf(ch.value());
        if (value instanceof ByteValue v) return BigDecimal.valueOf(v.value());
        if (value instanceof ShortValue v) return BigDecimal.valueOf(v.value());
        if (value instanceof IntegerValue v) return BigDecimal.valueOf(v.value());
        if (value instanceof LongValue v) return BigDecimal.valueOf(v.value());
        if (value instanceof FloatValue v && Float.isFinite(v.value())) return BigDecimal.valueOf(v.value());
        if (value instanceof DoubleValue v && Double.isFinite(v.value())) return BigDecimal.valueOf(v.value());
        if (value instanceof ObjectReference object) return object;
        throw new IOException("表达式不支持该变量类型");
    }
    static Object present(Object value) {
        if (value instanceof ObjectReference object) return java.util.Map.of("type", object.referenceType().name(), "objectId", Long.toString(object.uniqueID()));
        return value;
    }
    private boolean take(String token) { space(); if (input.startsWith(token, at)) { at += token.length(); return true; } return false; }
    private void space() { while (at < input.length() && Character.isWhitespace(input.charAt(at))) at++; }
    private static boolean bool(Object v) throws IOException { if (v instanceof Boolean b) return b; throw new IOException("条件需要布尔值"); }
    private static BigDecimal numeric(Object v) throws IOException { if (v instanceof BigDecimal n) return n; throw new IOException("运算需要数字"); }
    private static boolean equal(Object a, Object b) { return a instanceof BigDecimal && b instanceof BigDecimal ? ((BigDecimal) a).compareTo((BigDecimal) b) == 0 : Objects.equals(a, b); }
}
