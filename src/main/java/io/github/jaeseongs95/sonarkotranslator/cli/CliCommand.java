package io.github.jaeseongs95.sonarkotranslator.cli;

import java.util.Map;

public interface CliCommand {

    String name();

    void execute(Map<String, String> options) throws Exception;
}
