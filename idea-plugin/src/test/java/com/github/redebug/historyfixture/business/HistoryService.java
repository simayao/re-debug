package com.github.redebug.historyfixture.business;

import java.net.*;
import java.util.concurrent.*;

public final class HistoryService {
    public void process(String database, String url) throws Exception {
        int count = 0;
        for (int i = 0; i < 3; i++) count += i;
        new HistoryRepository().insert(database, count);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod("POST");
        try (java.io.InputStream input = connection.getInputStream()) { input.readAllBytes(); }
        finally { connection.disconnect(); }
        try { recursive(3); } catch (IllegalStateException expected) { count++; }
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try { executor.submit(() -> recursive(0)).get(); }
        catch (ExecutionException expected) { count++; }
        finally { executor.shutdown(); }
    }
    private int recursive(int depth) {
        if (depth == 0) throw new IllegalStateException("recorded failure");
        return recursive(depth - 1);
    }
}
