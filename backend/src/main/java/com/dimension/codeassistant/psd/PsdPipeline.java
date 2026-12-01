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

    private static final String EFFECTS_WARNING = "layer effects are not rendered";
    private static final List<String> EFFECT_KEYS = List.of("lrFX", "lfx2");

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
        for (RawLayer layer : allLayers) {
            if (layer.pixelCount() > options.maxPixels()) {
                degraded = true;
                reason = "layer pixel limit exceeded on layer " + layer.index() + ": "
                        + layer.pixelCount() + " > " + options.maxPixels();
                break;
            }
        }
        int limit = Math.min(allLayers.size(), options.maxLayers());
        if (allLayers.size() > options.maxLayers()) {
            degraded = true;
            reason = "layer limit exceeded: " + allLayers.size() + " > " + options.maxLayers();
        }

        boolean[] decodedByteBudgetExceeded = new boolean[limit];
        long requestedDecodedBytes = 0L;
        for (int i = 0; i < limit; i++) {
            RawLayer layer = allLayers.get(i);
            if (pixelsExceeded || layer.pixelCount() > options.maxPixels() || "GROUP".equals(layer.kind())) {
                continue;
            }
            long layerBytes = PsdDecoder.decodedByteCount(layer);
            if (layerBytes > options.maxDecodedBytes()
                    || requestedDecodedBytes > options.maxDecodedBytes() - layerBytes) {
                decodedByteBudgetExceeded[i] = true;
                degraded = true;
                reason = "decoded byte limit exceeded on layer " + layer.index();
            } else {
                requestedDecodedBytes += layerBytes;
            }
        }

        int parallelism = Math.max(1, Math.min(options.maxThreads(), Math.max(1, limit)));
        List<PsdLayerResult> results = new ArrayList<>();
        if (limit > 0) {
            ExecutorService pool = Executors.newFixedThreadPool(parallelism);
            try {
                List<Callable<PsdLayerResult>> tasks = new ArrayList<>(limit);
                for (int i = 0; i < limit; i++) {
                    RawLayer layer = allLayers.get(i);
                    boolean skipDecode = pixelsExceeded || layer.pixelCount() > options.maxPixels()
                            || decodedByteBudgetExceeded[i];
                    tasks.add(() -> process(layer, header, skipDecode, options));
                }
                List<Future<PsdLayerResult>> futures =
                        pool.invokeAll(tasks, options.timeoutMs(), TimeUnit.MILLISECONDS);
                boolean timedOut = false;
                for (int i = 0; i < futures.size(); i++) {
                    Future<PsdLayerResult> future = futures.get(i);
                    RawLayer layer = allLayers.get(i);
                    if (future.isCancelled()) {
                        timedOut = true;
                        results.add(process(layer, header, true, options));
                        continue;
                    }
                    try {
                        results.add(future.get());
                    } catch (ExecutionException ex) {
                        degraded = true;
                        reason = "decode failed on layer: " + rootMessage(ex);
                        results.add(process(layer, header, true, options));
                    }
                }
                for (int i = limit; i < allLayers.size(); i++) {
                    results.add(process(allLayers.get(i), header, true, options));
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

        if (results.stream().flatMap(layer -> layer.parseWarnings().stream())
                .anyMatch(warning -> warning.startsWith(EFFECTS_WARNING))) {
            degraded = true;
            reason = reason == null ? EFFECTS_WARNING : reason + "; " + EFFECTS_WARNING;
        }

        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
        return new PsdResult(header.width(), header.height(), allLayers.size(),
                results, degraded, reason, parallelism, elapsedMs, null, List.of());
    }

    private PsdLayerResult process(
            RawLayer layer, PsdHeader header, boolean skipDecode, PsdParseOptions options) {
        String classification = LayerClassifier.classify(layer, header.width(), header.height());
        PsdLayerResult.SliceRect bounds = new PsdLayerResult.SliceRect(
                layer.left(), layer.top(), layer.width(), layer.height());
        PsdTextParser.TextInfo text = layer.text();
        String textValue = text == null ? null : text.text();
        List<String> fontNames = text == null ? List.of() : text.fontNames();
        Double fontSize = text == null ? null : text.fontSize();
        List<Double> transform = text == null ? List.of() : text.transform();
        List<String> warnings = new ArrayList<>(text == null ? List.of() : text.warnings());
        for (String key : EFFECT_KEYS) {
            if (layer.additionalData().containsKey(key)) {
                warnings.add(EFFECTS_WARNING + ": " + key);
            }
        }
        if (skipDecode || "GROUP".equals(layer.kind())) {
            return new PsdLayerResult(layer.index(), layer.name(), classification, bounds, 0L, false,
                    layer.kind(), layer.parentIndex(), layer.depth(), layer.visible(), layer.opacity(),
                    layer.blendMode(), layer.clipping(), layer.maskData().length > 0, layer.additionalKeys(),
                    textValue, fontNames, fontSize, transform, warnings);
        }
        PsdDecoder.DecodedLayer decoded = PsdDecoder.decode(layer, options.maxDecodedBytes());
        return new PsdLayerResult(layer.index(), layer.name(), classification, bounds,
                decoded.totalBytes(), true, layer.kind(), layer.parentIndex(), layer.depth(), layer.visible(),
                layer.opacity(), layer.blendMode(), layer.clipping(), layer.maskData().length > 0,
                layer.additionalKeys(), textValue, fontNames, fontSize, transform, warnings);
    }

    private String rootMessage(ExecutionException ex) {
        Throwable cause = ex.getCause();
        return cause == null ? ex.getMessage() : cause.getMessage();
    }
}
