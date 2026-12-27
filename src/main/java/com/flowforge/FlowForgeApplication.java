package com.flowforge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Bootstraps the FlowForge modular monolith and its Spring-managed features.
 */
@SpringBootApplication
public class FlowForgeApplication {

    /**
     * Starts the application.
     *
     * @param args command-line arguments forwarded to Spring Boot
     */
    public static void main(String[] args) {
        SpringApplication.run(FlowForgeApplication.class, args);
    }
}
