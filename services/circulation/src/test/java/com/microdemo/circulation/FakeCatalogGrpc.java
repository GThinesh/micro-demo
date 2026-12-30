package com.microdemo.circulation;

import com.microdemo.catalog.grpc.CatalogInventoryGrpc;
import com.microdemo.catalog.grpc.ReleaseCopiesRequest;
import com.microdemo.catalog.grpc.ReleaseCopiesResponse;
import com.microdemo.catalog.grpc.ReserveCopiesRequest;
import com.microdemo.catalog.grpc.ReserveCopiesResponse;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory CatalogInventory gRPC server implementing the shared
 * contracts/proto/catalog.proto contract. Circulation's client tests run
 * against this real gRPC endpoint (client-side contract test) while Catalog's
 * own tests exercise the real server implementation.
 */
final class FakeCatalogGrpc {

    private final Server server;
    private final Map<UUID, List<CopyState>> books = new ConcurrentHashMap<>();
    private final AtomicInteger reserveCalls = new AtomicInteger();
    private final AtomicInteger releaseCalls = new AtomicInteger();
    private final AtomicBoolean unavailable = new AtomicBoolean();

    private FakeCatalogGrpc(Server server) {
        this.server = server;
    }

    static FakeCatalogGrpc start() {
        try {
            FakeCatalogGrpc[] holder = new FakeCatalogGrpc[1];
            Server server = ServerBuilder.forPort(0)
                    .addService(new Service(holder))
                    .build()
                    .start();
            FakeCatalogGrpc fake = new FakeCatalogGrpc(server);
            holder[0] = fake;
            return fake;
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start fake Catalog gRPC server", error);
        }
    }

    int port() {
        return server.getPort();
    }

    void stop() {
        server.shutdownNow();
    }

    synchronized void addBook(UUID bookId, int copies) {
        List<CopyState> list = new ArrayList<>();
        for (int index = 0; index < copies; index++) {
            list.add(new CopyState(UUID.randomUUID(), true));
        }
        books.put(bookId, list);
    }

    synchronized List<UUID> copyIds(UUID bookId) {
        List<CopyState> copies = books.get(bookId);
        return copies == null ? List.of() : copies.stream().map(copy -> copy.id).toList();
    }

    synchronized boolean hasBook(UUID bookId) {
        return books.containsKey(bookId);
    }

    synchronized int availableCount(UUID bookId) {
        List<CopyState> copies = books.get(bookId);
        return copies == null ? 0 : (int) copies.stream().filter(copy -> copy.available).count();
    }

    synchronized boolean isCopyAvailable(UUID bookId, UUID copyId) {
        List<CopyState> copies = books.get(bookId);
        if (copies == null) {
            return false;
        }
        return copies.stream()
                .filter(copy -> copy.id.equals(copyId))
                .findFirst()
                .map(copy -> copy.available)
                .orElse(false);
    }

    int reserveCalls() {
        return reserveCalls.get();
    }

    int releaseCalls() {
        return releaseCalls.get();
    }

    void setUnavailable(boolean value) {
        unavailable.set(value);
    }

    private static final class CopyState {
        private final UUID id;
        private boolean available;

        private CopyState(UUID id, boolean available) {
            this.id = id;
            this.available = available;
        }
    }

    private static final class Service extends CatalogInventoryGrpc.CatalogInventoryImplBase {

        private final FakeCatalogGrpc[] holder;

        private Service(FakeCatalogGrpc[] holder) {
            this.holder = holder;
        }

        @Override
        public void reserveCopies(ReserveCopiesRequest request,
                                  StreamObserver<ReserveCopiesResponse> responseObserver) {
            FakeCatalogGrpc fake = holder[0];
            fake.reserveCalls.incrementAndGet();
            if (fake.unavailable.get()) {
                responseObserver.onError(Status.UNAVAILABLE
                        .withDescription("catalog inventory is down")
                        .asRuntimeException());
                return;
            }
            UUID bookId;
            try {
                bookId = UUID.fromString(request.getBookId());
            } catch (IllegalArgumentException error) {
                responseObserver.onError(Status.INVALID_ARGUMENT
                        .withDescription("Invalid book_id: " + request.getBookId())
                        .asRuntimeException());
                return;
            }
            if (request.getCount() <= 0) {
                responseObserver.onError(Status.INVALID_ARGUMENT
                        .withDescription("count must be greater than 0")
                        .asRuntimeException());
                return;
            }
            synchronized (fake) {
                List<CopyState> copies = fake.books.get(bookId);
                if (copies == null) {
                    responseObserver.onError(Status.NOT_FOUND
                            .withDescription("Book " + bookId + " not found")
                            .asRuntimeException());
                    return;
                }
                List<CopyState> available = copies.stream()
                        .filter(copy -> copy.available)
                        .limit(request.getCount())
                        .toList();
                if (available.size() < request.getCount()) {
                    responseObserver.onError(Status.FAILED_PRECONDITION
                            .withDescription("Insufficient available copies for book " + bookId
                                    + ": requested " + request.getCount()
                                    + ", available " + available.size())
                            .asRuntimeException());
                    return;
                }
                for (CopyState copy : available) {
                    copy.available = false;
                }
                ReserveCopiesResponse.Builder response = ReserveCopiesResponse.newBuilder();
                available.forEach(copy -> response.addCopyIds(copy.id.toString()));
                responseObserver.onNext(response.build());
                responseObserver.onCompleted();
            }
        }

        @Override
        public void releaseCopies(ReleaseCopiesRequest request,
                                  StreamObserver<ReleaseCopiesResponse> responseObserver) {
            FakeCatalogGrpc fake = holder[0];
            fake.releaseCalls.incrementAndGet();
            if (fake.unavailable.get()) {
                responseObserver.onError(Status.UNAVAILABLE
                        .withDescription("catalog inventory is down")
                        .asRuntimeException());
                return;
            }
            UUID bookId;
            try {
                bookId = UUID.fromString(request.getBookId());
            } catch (IllegalArgumentException error) {
                responseObserver.onError(Status.INVALID_ARGUMENT
                        .withDescription("Invalid book_id: " + request.getBookId())
                        .asRuntimeException());
                return;
            }
            List<UUID> releaseIds = new ArrayList<>();
            for (String raw : request.getCopyIdsList()) {
                try {
                    releaseIds.add(UUID.fromString(raw));
                } catch (IllegalArgumentException error) {
                    responseObserver.onError(Status.INVALID_ARGUMENT
                            .withDescription("Invalid copy id: " + raw)
                            .asRuntimeException());
                    return;
                }
            }
            synchronized (fake) {
                List<CopyState> copies = fake.books.get(bookId);
                if (copies == null) {
                    responseObserver.onError(Status.NOT_FOUND
                            .withDescription("Book " + bookId + " not found")
                            .asRuntimeException());
                    return;
                }
                int released = 0;
                for (CopyState copy : copies) {
                    if (releaseIds.contains(copy.id) && !copy.available) {
                        copy.available = true;
                        released++;
                    }
                }
                responseObserver.onNext(ReleaseCopiesResponse.newBuilder().setReleased(released).build());
                responseObserver.onCompleted();
            }
        }
    }
}
