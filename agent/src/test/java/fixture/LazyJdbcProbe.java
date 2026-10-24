package fixture;

import java.sql.*;
import com.github.redebug.agent.InstrumentationProbeSupport;
import com.github.redebug.agent.Recorder;

public final class LazyJdbcProbe {
    public static void main(String[] args) throws Exception {
        Class.forName("org.h2.Driver");
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:startup");
             PreparedStatement statement = connection.prepareStatement("select ? as item")) {
            statement.setString(1, "discarded"); statement.clearParameters(); statement.setString(1, "startup-value");
            InstrumentationProbeSupport.prepare();
            Recorder.RequestScope scope = InstrumentationProbeSupport.begin();
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next() || !"startup-value".equals(result.getString(1))) throw new AssertionError("JDBC changed");
            }
            InstrumentationProbeSupport.finish(scope); InstrumentationProbeSupport.assertIdle();
        }
        System.out.println("PROBE_OK"); System.exit(0);
    }
}
