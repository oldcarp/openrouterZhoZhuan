package com.openrouter.relay.bootstrap;

import java.io.Console;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

public final class LocalBootstrap {

    private static final String CONFIG_LOCATION_PROPERTY = "spring.config.additional-location";
    private static final String CONFIG_ARG_PREFIX = "--config=";

    private LocalBootstrap() {
    }

    public static BootstrapResult prepare(String[] rawArgs) {
        List<String> springArgs = new ArrayList<>();
        boolean setup = false;
        boolean setupOnly = false;
        boolean noSetup = false;
        Path configPath = LocalConfigStore.defaultConfigPath();
        for (String arg : rawArgs == null ? new String[0] : rawArgs) {
            if ("--setup".equals(arg)) {
                setup = true;
            } else if ("--setup-only".equals(arg)) {
                setupOnly = true;
            } else if ("--no-setup".equals(arg)) {
                noSetup = true;
            } else if (arg.startsWith(CONFIG_ARG_PREFIX)) {
                String value = arg.substring(CONFIG_ARG_PREFIX.length()).trim();
                if (!value.isBlank()) {
                    configPath = Paths.get(LocalConfigStore.expandHome(value))
                            .toAbsolutePath().normalize();
                }
            } else {
                springArgs.add(arg);
            }
        }

        boolean configExists = Files.isRegularFile(configPath);
        boolean interactive = System.console() != null
                || "1".equals(System.getenv("OPENROUTER_RELAY_INTERACTIVE"));
        if (setup || setupOnly || (!configExists && !noSetup && interactive)) {
            Console console = System.console();
            SetupWizard.Prompt prompt = console == null
                    ? new SetupWizard.StreamPrompt(System.in, System.out)
                    : new SetupWizard.ConsolePrompt(console);
            new SetupWizard().run(configPath, prompt);
            configExists = true;
        }
        if (setupOnly) {
            return new BootstrapResult(false, configPath, List.of());
        }
        if (configExists && System.getProperty(CONFIG_LOCATION_PROPERTY) == null) {
            System.setProperty(CONFIG_LOCATION_PROPERTY, configPath.toUri().toString());
        }
        return new BootstrapResult(true, configPath, List.copyOf(springArgs));
    }

    public record BootstrapResult(boolean shouldStart, Path configPath, List<String> springArgs) {
    }
}