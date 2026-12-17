package com.apiscope.sample.config;

import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.data.web.config.EnableSpringDataWebSupport;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Cross-cutting infrastructure a real Spring Boot service configures once:
 * in-memory caching and a bounded async executor. No external broker or
 * cache server is required — a production deployment would swap the
 * {@link CacheManager} bean for Redis/Caffeine and the executor sizing for
 * its own workload, without touching business code.
 */
@Configuration
@EnableCaching
@EnableAsync
// Stable Page<T> JSON (content + page metadata) instead of serialising
// PageImpl internals — the shape real APIs should publish.
@EnableSpringDataWebSupport(
        pageSerializationMode = EnableSpringDataWebSupport.PageSerializationMode.VIA_DTO)
public class SampleAppConfig {

    /** Cache names used by the billing service layer. */
    public static final String INVOICES_CACHE = "invoices";

    /**
     * Size-bounded cache (see {@link BoundedCacheManager}): the default
     * ConcurrentMapCacheManager never evicts, so an id-keyed cache would
     * grow without limit.
     */
    @Bean
    public CacheManager cacheManager() {
        return new BoundedCacheManager(INVOICES_CACHE);
    }

    /**
     * Bounded executor for {@code @Async} work (invoice receipt events).
     * Bounded queue + named threads are the difference between a demo and
     * something you can operate: thread dumps stay readable and a burst
     * cannot exhaust memory.
     */
    @Bean(name = "taskExecutor")
    public Executor taskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("sample-async-");
        // Never reject into the caller: with the default abort policy a
        // full queue would fail the invoice create that published the
        // event. Caller-runs applies backpressure instead — the event
        // still processes, just on the publishing thread.
        executor.setRejectedExecutionHandler(
                new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
