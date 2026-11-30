package io.github.jaeseongs95.sonarkotranslator.sync;

import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Coordinates incremental source synchronization across registered {@link SyncTask} strategies.
 */
@Service
public class SyncService {

    private final SonarApiClient sonarApiClient;
    private final List<SyncTask> tasks;

    public SyncService(SonarApiClient sonarApiClient, List<SyncTask> tasks) {
        this.sonarApiClient = sonarApiClient;
        this.tasks = tasks.stream()
                .sorted(Comparator.comparingInt(SyncTask::order))
                .toList();
    }

    public void syncAll(String scope, String settingsJsonPath) throws Exception {
        String version = sonarApiClient.fetchVersion();
        System.out.println("SonarQube version: " + version);
        SyncContext ctx = new SyncContext(version, settingsJsonPath);
        for (SyncTask task : tasks) {
            if (("all".equals(scope) && task.includedInAll()) || task.scope().equals(scope)) {
                task.sync(ctx);
            }
        }
    }
}
