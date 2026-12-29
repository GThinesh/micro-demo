package com.microdemo.search.index;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Serializes event-driven index writes with a full rebuild so a rebuild never
 * resets metadata or Meilisearch while an event is half-applied.
 */
@Component
public class IndexCoordinator {

    private final ReentrantLock lock = new ReentrantLock();

    public Lock lock() {
        return lock;
    }
}
