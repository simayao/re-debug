package com.github.redebug.historyfixture.business;

import java.sql.*;

public final class HistoryRepository {
    public void insert(String database, int value) throws SQLException {
        try (Connection connection = DriverManager.getConnection(database);
             PreparedStatement statement = connection.prepareStatement("INSERT INTO events VALUES (?)")) {
            statement.setInt(1, value); statement.executeUpdate();
        }
    }
}
