package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;

import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * The same engine behind three access disciplines, to show what contention costs:
 * <ul>
 *   <li>{@code lockFree}: the real thing, one volatile read.</li>
 *   <li>{@code readWriteLock}: readers share a lock; no writer ever comes, yet every read CASes the
 *       shared reader count, so cores fight over one cache line.</li>
 *   <li>{@code synchronized}: one search at a time.</li>
 * </ul>
 */
public final class Searchers {

    public interface Searcher {
        int search(SearchRequest req, SearchResult out);
    }

    private Searchers() {
    }

    public static Searcher of(String discipline, SearchEngine engine) {
        switch (discipline) {
            case "lockFree":
                return engine::search;
            case "readWriteLock":
                return new ReadWriteLocked(engine);
            case "synchronized":
                return new Synchronized(engine);
            default:
                throw new IllegalArgumentException(discipline);
        }
    }

    private static final class ReadWriteLocked implements Searcher {
        private final SearchEngine engine;
        private final ReentrantReadWriteLock.ReadLock read = new ReentrantReadWriteLock().readLock();

        ReadWriteLocked(SearchEngine engine) {
            this.engine = engine;
        }

        @Override
        public int search(SearchRequest req, SearchResult out) {
            read.lock();
            try {
                return engine.search(req, out);
            } finally {
                read.unlock();
            }
        }
    }

    private static final class Synchronized implements Searcher {
        private final SearchEngine engine;

        Synchronized(SearchEngine engine) {
            this.engine = engine;
        }

        @Override
        public synchronized int search(SearchRequest req, SearchResult out) {
            return engine.search(req, out);
        }
    }
}
