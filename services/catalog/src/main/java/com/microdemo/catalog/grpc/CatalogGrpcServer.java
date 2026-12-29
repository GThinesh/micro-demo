package com.microdemo.catalog.grpc;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.health.v1.HealthCheckResponse.ServingStatus;
import io.grpc.protobuf.services.HealthStatusManager;
import io.grpc.protobuf.services.ProtoReflectionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Boots Catalog's plain grpc-java server alongside the Spring MVC app, with
 * gRPC health checking and server reflection enabled for in-mesh debugging.
 */
@Component
public class CatalogGrpcServer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(CatalogGrpcServer.class);

    private final int configuredPort;
    private final CatalogInventoryEndpoint endpoint;
    private final HealthStatusManager health = new HealthStatusManager();
    private volatile Server server;

    public CatalogGrpcServer(@Value("${catalog.grpc.port:9090}") int configuredPort,
                             CatalogInventoryEndpoint endpoint) {
        this.configuredPort = configuredPort;
        this.endpoint = endpoint;
    }

    @Override
    public synchronized void start() {
        if (server != null) {
            return;
        }
        try {
            Server started = ServerBuilder.forPort(configuredPort)
                    .addService(endpoint)
                    .addService(health.getHealthService())
                    .addService(ProtoReflectionService.newInstance())
                    .build()
                    .start();
            health.setStatus("", ServingStatus.SERVING);
            health.setStatus(CatalogInventoryGrpc.SERVICE_NAME, ServingStatus.SERVING);
            server = started;
            log.info("Catalog gRPC server listening on port {}", started.getPort());
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start Catalog gRPC server on port " + configuredPort, error);
        }
    }

    @Override
    public synchronized void stop() {
        Server current = server;
        server = null;
        if (current == null) {
            return;
        }
        health.enterTerminalState();
        current.shutdownNow();
        try {
            current.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        Server current = server;
        return current != null && !current.isShutdown();
    }

    public int getPort() {
        Server current = server;
        return current == null ? -1 : current.getPort();
    }
}
