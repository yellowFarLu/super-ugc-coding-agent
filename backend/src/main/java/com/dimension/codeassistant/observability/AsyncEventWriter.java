package com.dimension.codeassistant.observability;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 有界队列 + 单线程异步落库。队列满或落库失败时写本地 spool 文件，绝不阻塞、绝不抛弃关键事件。
 */
@Component
public class AsyncEventWriter {

    private static final Logger log = LoggerFactory.getLogger(AsyncEventWriter.class);

    private final EventRepository repository;
    private final ObjectMapper objectMapper;
    private final int queueCapacity;
    private final Path spoolPath;

    private final AtomicInteger pending = new AtomicInteger();
    private volatile boolean running;
    private BlockingQueue<TraceEvent> queue;
    private ExecutorService worker;
    private final Object spoolLock = new Object();

    public AsyncEventWriter(EventRepository repository,
                            ObjectMapper objectMapper,
                            @Value("${observability.event.queue-capacity:10000}") int queueCapacity,
                            @Value("${observability.event.spool-path:logs/trace-event-spool.jsonl}") String spoolPath) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.queueCapacity = queueCapacity;
        this.spoolPath = Path.of(spoolPath);
    }

    @PostConstruct
    void start() {
        queue = new ArrayBlockingQueue<>(queueCapacity);
        running = true;
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "trace-event-writer");
            t.setDaemon(true);
            return t;
        });
        worker.submit(this::drainLoop);
        log.info("trace event writer started, queueCapacity={}, spoolPath={}", queueCapacity, spoolPath);
    }

    /**
     * 非阻塞入队。队列满时直接落入本地 spool 并告警，调用方不受影响。
     *
     * @return true 表示入队成功；false 表示已降级写入 spool
     */
    public boolean enqueue(TraceEvent event) {
        pending.incrementAndGet();
        if (!running || !queue.offer(event)) {
            spool(event, "queue_full");
            pending.decrementAndGet();
            log.warn("trace event queue full, event spooled to local file, eventId={}", event.eventId());
            return false;
        }
        return true;
    }

    /**
     * 等待队列与在途事件全部处理完成，用于测试与优雅停机。
     */
    public void flush(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (pending.get() > 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @PreDestroy
    void stop() {
        running = false;
        if (worker != null) {
            flush(Duration.ofSeconds(5));
            worker.shutdown();
            try {
                worker.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void drainLoop() {
        while (running || (queue != null && !queue.isEmpty())) {
            TraceEvent event;
            try {
                event = queue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (event == null) {
                continue;
            }
            try {
                repository.saveIfAbsent(event);
            } catch (RuntimeException ex) {
                spool(event, "db_write_failed");
                log.error("trace event persist failed, spooled locally, eventId={}", event.eventId(), ex);
            } finally {
                pending.decrementAndGet();
            }
        }
    }

    private void spool(TraceEvent event, String reason) {
        synchronized (spoolLock) {
            try {
                Path parent = spoolPath.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                String line;
                try {
                    line = objectMapper.writeValueAsString(new SpoolRecord(event, reason));
                } catch (IOException serializationFailure) {
                    line = event.toString();
                }
                try (BufferedWriter writer = Files.newBufferedWriter(spoolPath, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    writer.write(line);
                    writer.newLine();
                }
            } catch (IOException ioFailure) {
                log.error("failed to spool trace event, eventId={}", event.eventId(), ioFailure);
            }
        }
    }

    private record SpoolRecord(TraceEvent event, String reason) {
    }
}
