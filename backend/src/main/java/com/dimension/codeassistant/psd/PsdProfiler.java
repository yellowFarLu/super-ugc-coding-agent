package com.dimension.codeassistant.psd;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;

/**
 * PSD 解析 profiling：对真实文件的读入、解析、解码、分类、切片阶段分别计时。
 */
@Service
public class PsdProfiler {

    public ProfileReport profile(Path psd) {
        long uploadStart = System.nanoTime();
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(psd);
        } catch (IOException ex) {
            throw new PsdParseException("cannot read psd file: " + psd, ex);
        }
        long parseStart = System.nanoTime();
        PsdDocument document = PsdReader.read(bytes);
        long decodeStart = System.nanoTime();
        long decodedBytes = 0L;
        for (RawLayer layer : document.layers()) {
            decodedBytes += PsdDecoder.decode(layer).totalBytes();
        }
        long classifyStart = System.nanoTime();
        int classified = 0;
        for (RawLayer layer : document.layers()) {
            LayerClassifier.classify(layer, document.header().width(), document.header().height());
            classified++;
        }
        long sliceStart = System.nanoTime();
        long slicePixels = 0L;
        for (RawLayer layer : document.layers()) {
            slicePixels += (long) layer.width() * layer.height();
        }
        long sliceEnd = System.nanoTime();

        Map<String, Long> stages = new LinkedHashMap<>();
        stages.put("upload", micros(uploadStart, parseStart));
        stages.put("parse", micros(parseStart, decodeStart));
        stages.put("decode", micros(decodeStart, classifyStart));
        stages.put("classify", micros(classifyStart, sliceStart));
        stages.put("slice", micros(sliceStart, sliceEnd));
        if (decodedBytes < 0 || classified < 0 || slicePixels < 0) {
            throw new IllegalStateException("profiling counters overflowed");
        }

        return new ProfileReport(
                document.header().width(),
                document.header().height(),
                document.header().depth(),
                document.layers().size(),
                stages);
    }

    private long micros(long startNanos, long endNanos) {
        return Math.max(0L, (endNanos - startNanos) / 1_000L);
    }
}
