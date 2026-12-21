package com.openrouter.relay;

import com.openrouter.relay.bootstrap.LocalBootstrap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class RelayApplication {

    public static void main(String[] args) {
        LocalBootstrap.BootstrapResult bootstrap = LocalBootstrap.prepare(args);
        if (!bootstrap.shouldStart()) {
            return;
        }
        SpringApplication.run(RelayApplication.class,
                bootstrap.springArgs().toArray(String[]::new));
    }
}