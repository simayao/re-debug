package com.github.redebug.sample.scenario;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import java.sql.*;

/** Local test database. Each successful insert commits once on the original request. */
@Repository
public class ScenarioOrderRepository {
    private final String database;
    public ScenarioOrderRepository(@Value("${redebug.scenario.database:jdbc:h2:mem:redebug_scenario;DB_CLOSE_DELAY=-1}") String database) throws Exception {
        this.database = database;
        Class.forName("org.h2.Driver");
        try (Connection connection = DriverManager.getConnection(database); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS scenario_orders (order_id VARCHAR(64) PRIMARY KEY, customer_id VARCHAR(64), total_cents BIGINT, carrier_reference VARCHAR(64))");
        }
    }
    public void insert(String id, String customer, long total, String carrierReference) throws SQLException {
        String sql = "INSERT INTO scenario_orders (order_id,customer_id,total_cents,carrier_reference) VALUES (?,?,?,?)";
        try (Connection connection = DriverManager.getConnection(database); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id); statement.setString(2, customer); statement.setLong(3, total); statement.setString(4, carrierReference);
            statement.executeUpdate();
        }
    }
    public long count() throws SQLException {
        try (Connection connection = DriverManager.getConnection(database); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM scenario_orders")) {
            rows.next(); return rows.getLong(1);
        }
    }
}
