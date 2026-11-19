package com.dimension.codeassistant.psd;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Service;

/**
 * 并发解析流水线：仅对 profiling 证明彼此独立的图层解码/分类/切片并发；
 * 超限或超时返回部分结果并显式标记 degraded，绝不整单挂死。
 */
@Service
public class PsdPipeline {

    public PsdResult parse(Path psd, PsdParseOptions options) {
        long startedAt = System.nanoTime();
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(psd);
        } catch (IOException ex) {
            throw new PsdParseException("cannot read psd file: " + psd, ex);
        }
        PsdDocument document = PsdReader.read(bytes);
        PsdHeader header = document.header();
        List<RawLayer> allLayers = document.layers();

        boolean degraded = false;
        String reason = null;
        boolean pixelsExceeded = header.pixels() > options.maxPixels();
        if (pixelsExceeded) {
            degraded = true;
            reason = "pixel limit exceeded: " + header.pixels() + " > " + options.maxPixels();
        }
        int limit = Math.min(allLayers.size(), options.maxLayers());
        if (allLayers.size() > options.maxLayers()) {
            degraded = true;
            reason = "layer limit exceeded: " + allLayers.size() + " > " + options.maxLayers();
        }

        int parallelism = Math.max(1, Math.min(options.maxThreads(), Math.max(1, limit)));
        List<PsdLayerResult> results = new ArrayList<>();
        if (limit > 0) {
            ExecutorService pool = Executors.newFixedThreadPool(parallelism);
            try {
                List<Callable<PsdLayerResult>> tasks = new ArrayList<>(limit);
                for (RawLayer layer : allLayers.subList(0, limit)) {
                    tasks.add(() -> process(layer, header, pixelsExceeded));
                }
                List<Future<PsdLayerResult>> futures =
                        pool.invokeAll(tasks, options.timeoutMs(), TimeUnit.MILLISECONDS);
                boolean timedOut = false;
                for (Future<PsdLayerResult> future : futures) {
                    if (future.isCancelled()) {
                        timedOut = true;
                        continue;
                    }
                    try {
                        results.add(future.get());
                    } catch (ExecutionException ex) {
                        degraded = true;
                        reason = "decode failed on layer: " + rootMessage(ex);
                    }
                }
                if (timedOut) {
                    degraded = true;
                    reason = "deadline exceeded after " + options.timeoutMs() + "ms";
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new PsdParseException("psd parsing interrupted", ex);
            } finally {
                pool.shutdownNow();
            }
        }

        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
        return new PsdResult(header.width(), header.height(), allLayers.size(),
                results, degraded, reason, parallelism, elapsedMs);
    }

    private PsdLayerResult process(RawLayer layer, PsdHeader header, boolean pixelsExceeded) {
        String classification = LayerClassifier.classify(layer, header.width(), header.height());
        PsdLayerResult.SliceRect bounds = new PsdLayerResult.SliceRect(
                layer.left(), layer.top(), layer.width(), layer.height());
        if (pixelsExceeded) {
            return new PsdLayerResult(layer.index(), layer.name(), classification, bounds, 0L, false);
        }
        PsdDecoder.DecodedLayer decoded = PsdDecoder.decode(layer);
        return new PsdLayerResult(layer.index(), layer.name(), classification, bounds,
                decoded.totalBytes(), true);
    }

    private String rootMessage(ExecutionException ex) {
        Throwable cause = ex.getCause();
        return cause == null ? ex.getMessage() : cause.getMessage();
    }
}
