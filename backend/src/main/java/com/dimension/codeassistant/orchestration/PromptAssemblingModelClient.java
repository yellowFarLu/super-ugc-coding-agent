package com.dimension.codeassistant.orchestration;

import com.dimension.codeassistant.memory.MemoryAwarePromptAssembler;
import com.dimension.codeassistant.memory.PromptRequest;
import org.springframework.stereotype.Component;

@Component
public class PromptAssemblingModelClient {

    private final ModelClient delegate;
    private final MemoryAwarePromptAssembler promptAssembler;

    public PromptAssemblingModelClient(ModelClient delegate, MemoryAwarePromptAssembler promptAssembler) {
        this.delegate = delegate;
        this.promptAssembler = promptAssembler;
    }

    public ModelClient.Completion complete(PromptRequest request, String image) {
        return delegate.complete(promptAssembler.assemble(request).text(), image);
    }

    public ModelClient.Completion completeStream(PromptRequest request, String image,
                                                 ModelClient.DeltaConsumer onDelta) {
        return delegate.completeStream(promptAssembler.assemble(request).text(), image, onDelta);
    }
}
