package com.github.redebug.historyfixture.business;

public final class HistoryController {
    public void handle(String database, String url) throws Exception { new HistoryService().process(database, url); }
}
