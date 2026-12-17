package com.apiscope.sample.config;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.AbstractValueAdaptingCache;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A tiny size-bounded in-memory {@link CacheManager} for the sample app.
 *
 * <p>Spring's {@code ConcurrentMapCacheManager} never evicts, so a cache
 * keyed by invoice id grows forever — fine for a five-minute demo, a slow
 * leak in anything real. This manager caps each cache at
 * {@value #MAX_ENTRIES} entries and evicts the least-recently-used entry
 * when full. No new dependency (Caffeine would be the production choice);
 * the point is that the bound exists and is visible in code.</p>
 */
public class BoundedCacheManager implements CacheManager {

    static final int MAX_ENTRIES = 1_000;

    private final Map<String, Cache> caches = new ConcurrentHashMap<>();

    public BoundedCacheManager(String... cacheNames) {
        for (String name : cacheNames) {
            caches.put(name, new BoundedCache(name, MAX_ENTRIES));
        }
    }

    @Override
    public Cache getCache(String name) {
        return caches.computeIfAbsent(name, n -> new BoundedCache(n, MAX_ENTRIES));
    }

    @Override
    public Collection<String> getCacheNames() {
        return caches.keySet();
    }

    /** Access-ordered map with eldest-entry eviction, guarded by its own lock. */
    static final class BoundedCache extends AbstractValueAdaptingCache {

        private final String name;
        private final Map<Object, Object> store;

        BoundedCache(String name, int maxEntries) {
            super(true);
            this.name = name;
            this.store = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Object, Object> eldest) {
                    return size() > maxEntries;
                }
            };
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public Object getNativeCache() {
            return store;
        }

        @Override
        protected Object lookup(Object key) {
            synchronized (store) {
                return store.get(key);
            }
        }

        @Override
        public <T> T get(Object key, Callable<T> valueLoader) {
            Object value = lookup(key);
            if (value != null) {
                @SuppressWarnings("unchecked")
                T cached = (T) fromStoreValue(value);
                return cached;
            }
            T loaded;
            try {
                loaded = valueLoader.call();
            } catch (Exception ex) {
                throw new ValueRetrievalException(key, valueLoader, ex);
            }
            put(key, loaded);
            return loaded;
        }

        @Override
        public void put(Object key, Object value) {
            synchronized (store) {
                store.put(key, toStoreValue(value));
            }
        }

        @Override
        public ValueWrapper putIfAbsent(Object key, Object value) {
            synchronized (store) {
                Object existing = store.get(key);
                if (existing != null) {
                    return toValueWrapper(existing);
                }
                store.put(key, toStoreValue(value));
                return null;
            }
        }

        @Override
        public void evict(Object key) {
            synchronized (store) {
                store.remove(key);
            }
        }

        @Override
        public void clear() {
            synchronized (store) {
                store.clear();
            }
        }
    }
}
