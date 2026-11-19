package com.dimension.codeassistant.psd;

import java.util.List;

public record PsdDocument(PsdHeader header, List<RawLayer> layers) {

    public PsdDocument {
        layers = List.copyOf(layers);
    }
}
