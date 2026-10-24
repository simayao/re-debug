package com.github.redebug.agent;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

public final class JdbcCapture {
    private static final Map<Object, StatementState> STATEMENTS =
        Collections.synchronizedMap(new WeakHashMap<Object, StatementState>());
    private static final Map<Object, Object> RESULTS =
        Collections.synchronizedMap(new WeakHashMap<Object, Object>());

    private JdbcCapture() {}

    public static void startupPrepared(Object statement, String sql) {
        try { prepared(statement, sql); } catch (Throwable ignored) { }
    }
    public static void startupParameter(Object statement, int index, Object value) {
        try { parameter(statement, index, value); } catch (Throwable ignored) { }
    }
    public static void startupClearParameters(Object statement) {
        try { clearParameters(statement); } catch (Throwable ignored) { }
    }
    public static void prepared(Object statement, String sql) {
        if (statement != null) STATEMENTS.put(statement, new StatementState(sql));
    }

    public static void parameter(Object statement, int index, Object value) {
        StatementState state = state(statement, null);
        synchronized (state) {
            state.parameters.put(Integer.toString(index), Recorder.redactJdbcParameters() ? "<redacted>" : Recorder.safeValue(value));
        }
    }

    public static void clearParameters(Object statement) {
        StatementState state = STATEMENTS.get(statement);
        if (state != null) synchronized (state) { state.parameters.clear(); }
    }

    public static void executed(Object statement, String operation, String directSql,
                                Object result, Throwable failure) {
        if (!Recorder.isTracing()) return;
        StatementState state = state(statement, directSql);
        String sql = directSql == null || directSql.isEmpty() ? state.sql : directSql;
        Map<String, String> fields = new LinkedHashMap<String, String>();
        fields.put("operation", operation);
        fields.put("sql", sql == null ? "" : sql);
        synchronized (state) {
            for (Map.Entry<String, String> parameter : state.parameters.entrySet()) {
                fields.put("parameter." + parameter.getKey(), parameter.getValue());
            }
        }
        fields.put("result", Recorder.safeValue(result));
        if (failure != null) fields.put("failure", failure.getClass().getName() + ": " + Recorder.safeValue(failure.getMessage()));
        Recorder.interaction("JDBC_EXECUTE", fields);
        if (result != null && operation.toLowerCase().contains("query")) RESULTS.put(result, statement);
    }

    public static void resultValue(Object resultSet, Object column, Object value) {
        if (!Recorder.isTracing()) return;
        Map<String, String> fields = new LinkedHashMap<String, String>();
        fields.put("column", Recorder.safeValue(column));
        fields.put("value", Recorder.safeValue(value));
        Object statement = RESULTS.get(resultSet);
        StatementState state = statement == null ? null : STATEMENTS.get(statement);
        if (state != null) fields.put("sql", state.sql == null ? "" : state.sql);
        Recorder.interaction("JDBC_RESULT", fields);
    }

    private static StatementState state(Object statement, String sql) {
        StatementState state = STATEMENTS.get(statement);
        if (state != null) return state;
        state = new StatementState(sql);
        if (statement != null) STATEMENTS.put(statement, state);
        return state;
    }

    private static final class StatementState {
        final String sql;
        final Map<String, String> parameters = new LinkedHashMap<String, String>();
        StatementState(String sql) { this.sql = sql; }
    }
}
