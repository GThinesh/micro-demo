package com.microdemo.circulation;

import com.microdemo.circulation.service.CatalogInventoryClient;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Consumer-driven Pact contract check for the Circulation -> Catalog gRPC
 * call. Verifies the shared gRPC contract against the proto definition and
 * exercises ReserveCopies/ReleaseCopies through the real gRPC client.
 */
class CatalogGrpcPactContractTest {

    @Test
    void circulationToCatalogGrpcCallHonorsPactContract() throws Exception {
        JsonNode contract = new ObjectMapper().readTree(
                Files.readString(Path.of("..", "..", "contracts", "pact", "circulation-catalog-grpc.json")));
        assertThat(contract.path("consumer").path("name").asText()).isEqualTo("circulation-service");
        assertThat(contract.path("provider").path("name").asText()).isEqualTo("catalog-service");
        assertThat(contract.path("transport").asText()).isEqualTo("grpc");
        assertThat(contract.path("service").asText()).isEqualTo("catalog.v1.CatalogInventory");
        assertThat(contract.path("interactions")).hasSize(2);

        String proto = Files.readString(Path.of("..", "..", "contracts", "proto", "catalog.proto"));
        assertThat(proto).contains("service CatalogInventory", "rpc ReserveCopies", "rpc ReleaseCopies",
                "ReserveCopiesRequest", "ReserveCopiesResponse", "ReleaseCopiesRequest",
                "ReleaseCopiesResponse", "copy_ids", "released");

        FakeCatalogGrpc catalog = FakeCatalogGrpc.start();
        ManagedChannel channel = ManagedChannelBuilder.forAddress("127.0.0.1", catalog.port())
                .usePlaintext().build();
        try {
            CatalogInventoryClient client = new CatalogInventoryClient(channel, 3000);
            UUID bookId = UUID.randomUUID();
            catalog.addBook(bookId, 2);
            List<UUID> reserved = client.reserveCopies(bookId, 1);
            assertThat(reserved).hasSize(1);
            assertThat(catalog.isCopyAvailable(bookId, reserved.get(0))).isFalse();
            int released = client.releaseCopies(bookId, reserved);
            assertThat(released).isEqualTo(1);
            assertThat(catalog.isCopyAvailable(bookId, reserved.get(0))).isTrue();
        } finally {
            channel.shutdownNow();
            catalog.stop();
        }
    }
}
