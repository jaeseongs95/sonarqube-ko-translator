package io.github.jaeseongs95.sonarkotranslator.cli;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class CliDispatcher implements ApplicationRunner {

    private final Map<String, CliCommand> commands;

    public CliDispatcher(List<CliCommand> commandList) {
        this.commands = commandList.stream()
                .collect(Collectors.toUnmodifiableMap(CliCommand::name, Function.identity()));
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        String[] raw = args.getSourceArgs();
        if (raw.length == 0 || raw[0].startsWith("-")) {
            return;
        }
        String cmdName = raw[0];
        CliCommand command = commands.get(cmdName);
        if (command == null) {
            throw new IllegalArgumentException("Unknown command: " + cmdName);
        }
        command.execute(parseFlags(raw, 1));
    }

    static Map<String, String> parseFlags(String[] raw, int start) {
        Map<String, String> map = new HashMap<>();
        for (int i = start; i < raw.length; i++) {
            if (raw[i].startsWith("--") && i + 1 < raw.length) {
                map.put(raw[i], raw[i + 1]);
                i++;
            }
        }
        return map;
    }

    public static String requireOpt(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing required option: " + key);
        }
        return v;
    }
}
