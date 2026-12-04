package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.sun.jdi.*;
import java.math.BigDecimal;
import java.util.regex.*;

/** Assigns a literal or an existing reference, without invoking application code. Manager thread only. */
final class JavaDebugMutation {
    private static final Pattern PATH = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*|\\[\\d+\\])*");
    private static final Pattern PART = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$]*)|\\[(\\d+)\\]");
    private static final Pattern NUMBER = Pattern.compile("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?[fFdDlL]?");
    private interface Slot {
        String type();
        Value get();
        void set(Value value) throws Exception;
        default boolean writable() { return true; }
    }
    static void validateTarget(String path) {
        if (path.length() > 512 || !PATH.matcher(path).matches() || path.equals("this"))
            throw new IllegalArgumentException("Target must be a local/parameter, instance field path, or array element (for example order.amount or items[0])");
    }
    static JsonObject assign(StackFrameProxyImpl proxy, String target, String expression) throws Exception {
        validateTarget(target);
        if (expression.length() > 4096) throw new IllegalArgumentException("Value is too long");
        StackFrame frame = proxy.getStackFrame();
        Slot slot = resolve(frame, target);
        if (!slot.writable()) throw new IllegalArgumentException("Final fields cannot be changed");
        Value before = slot.get(); Value next = replacement(frame, expression.trim(), slot.type());
        JsonObject result = new JsonObject(); result.addProperty("target", target); result.addProperty("type", slot.type());
        result.add("before", describe(before));
        slot.set(next);
        result.add("after", describe(slot.get()));
        proxy.getVirtualMachine().clearCaches();
        return result;
    }
    private static Slot resolve(StackFrame frame, String path) throws Exception {
        if (path.length() > 512 || !PATH.matcher(path).matches()) throw new IllegalArgumentException("Invalid value path");
        Matcher parts = PART.matcher(path); parts.find(); String root = parts.group(1);
        Slot slot;
        if (root.equals("this")) {
            ObjectReference self = frame.thisObject();
            if (self == null) throw new IllegalArgumentException("No this object in a static frame");
            slot = new Slot() { public String type() { return self.referenceType().name(); } public Value get() { return self; } public void set(Value value) { throw new IllegalArgumentException("Cannot assign this"); } };
        } else {
            LocalVariable variable;
            try { variable = frame.visibleVariableByName(root); }
            catch (AbsentInformationException missing) { throw new IllegalArgumentException("Local variable debug information is unavailable"); }
            if (variable != null) {
                slot = new Slot() {
                    public String type() { return variable.typeName(); }
                    public Value get() { return frame.getValue(variable); }
                    public void set(Value value) throws Exception { frame.setValue(variable, value); }
                };
            } else slot = field(frame.thisObject(), root);
        }
        while (parts.find()) {
            Value parent = slot.get();
            if (parts.group(1) != null) {
                if (!(parent instanceof ObjectReference object)) throw new IllegalArgumentException("Field parent is null or not an object");
                slot = field(object, parts.group(1));
            } else {
                if (!(parent instanceof ArrayReference array)) throw new IllegalArgumentException("Target is not an array");
                int index;
                try { index = Integer.parseInt(parts.group(2)); } catch (NumberFormatException invalid) { throw new IllegalArgumentException("Array index out of range"); }
                if (index >= array.length()) throw new IllegalArgumentException("Array index out of range");
                slot = new Slot() {
                    public String type() { return ((ArrayType) array.type()).componentTypeName(); }
                    public Value get() { return array.getValue(index); }
                    public void set(Value value) throws Exception { array.setValue(index, value); }
                };
            }
        }
        return slot;
    }
    private static Slot field(ObjectReference object, String name) {
        if (object == null) throw new IllegalArgumentException("Unknown local/parameter or no this object: " + name);
        Field field = object.referenceType().fieldByName(name);
        if (field == null || field.isStatic()) throw new IllegalArgumentException("Unknown instance field: " + name);
        return new Slot() {
            public String type() { return field.typeName(); }
            public Value get() { return object.getValue(field); }
            public void set(Value value) throws Exception { object.setValue(field, value); }
            public boolean writable() { return !field.isFinal(); }
        };
    }
    private static Value replacement(StackFrame frame, String expression, String type) throws Exception {
        VirtualMachine vm = frame.virtualMachine();
        if (expression.equals("null")) {
            if (java.util.Set.of("boolean", "byte", "short", "int", "long", "float", "double", "char").contains(type)) throw new IllegalArgumentException("Primitive variable cannot be null");
            return null;
        }
        if (expression.equals("true") || expression.equals("false")) return vm.mirrorOf(Boolean.parseBoolean(expression));
        if (expression.startsWith("\"") || expression.startsWith("'")) {
            JsonElement parsed;
            try { parsed = JsonParser.parseString(expression); } catch (RuntimeException invalid) { throw new IllegalArgumentException("Invalid string/character literal"); }
            if (!parsed.isJsonPrimitive() || !parsed.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Invalid literal");
            String text = parsed.getAsString();
            if (expression.startsWith("'")) { if (text.length() != 1) throw new IllegalArgumentException("Character literal must contain one character"); return vm.mirrorOf(text.charAt(0)); }
            return vm.mirrorOf(text);
        }
        if (NUMBER.matcher(expression).matches()) {
            String number = expression.replaceFirst("[fFdDlL]$", "");
            try {
                BigDecimal decimal = new BigDecimal(number);
                switch (type) {
                    case "byte": return vm.mirrorOf(decimal.byteValueExact());
                    case "short": return vm.mirrorOf(decimal.shortValueExact());
                    case "int": return vm.mirrorOf(decimal.intValueExact());
                    case "long": return vm.mirrorOf(decimal.longValueExact());
                    case "float": { float value = decimal.floatValue(); if (!Float.isFinite(value)) throw new ArithmeticException(); return vm.mirrorOf(value); }
                    case "double": { double value = decimal.doubleValue(); if (!Double.isFinite(value)) throw new ArithmeticException(); return vm.mirrorOf(value); }
                    default: throw new IllegalArgumentException("Numeric literal requires a numeric primitive target");
                }
            } catch (ArithmeticException invalid) { throw new IllegalArgumentException("Numeric value is out of range or loses its fractional part for " + type); }
        }
        return resolve(frame, expression).get();
    }
    static JsonElement describe(Value value) {
        if (value == null) return JsonNull.INSTANCE;
        if (value instanceof StringReference string) { String text = string.value(); return new JsonPrimitive(text.substring(0, Math.min(text.length(), 4096))); }
        if (value instanceof PrimitiveValue) return new JsonPrimitive(value.toString());
        JsonObject object = new JsonObject(); object.addProperty("type", value.type().name());
        if (value instanceof ObjectReference reference) object.addProperty("objectId", reference.uniqueID());
        return object;
    }
}
