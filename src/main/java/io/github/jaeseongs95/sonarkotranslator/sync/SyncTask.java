package io.github.jaeseongs95.sonarkotranslator.sync;

public interface SyncTask {

    String scope();

    int order();

    default boolean includedInAll() {
        return true;
    }

    void sync(SyncContext ctx) throws Exception;
}
