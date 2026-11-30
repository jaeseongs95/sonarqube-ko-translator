package io.github.jaeseongs95.sonarkotranslator.sync;

public interface SyncTask {

    String scope();

    int order();

    void sync(SyncContext ctx) throws Exception;
}
