package com.github.redebug.historyfixture.business;

import java.sql.*;

public final class HistoryRepository {
    public void insert(String database, int value) throws SQLException {
        try (Connection connection = DriverManager.getConnection(database);
             PreparedStatement statement = connection.prepareStatement("INSERT INTO events VALUES (?)")) {
            statement.setInt(1, value); statement.executeUpdate();
            statement.clearParameters();
        }
        try (Connection connection = DriverManager.getConnection(database);
             PreparedStatement statement = connection.prepareStatement("SELECT CAST(? AS VARCHAR)")) {
            statement.setString(1, "jdbc-stale-parameter");
            statement.clearParameters();
            statement.setNull(1, Types.VARCHAR);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || rows.getString(1) != null) throw new SQLException("Expected SQL NULL");
            }
            statement.setString(1, "jdbc-fresh-value");
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || !"jdbc-fresh-value".equals(rows.getString(1))) throw new SQLException("Wrong query value");
            }
        }
    }
}
