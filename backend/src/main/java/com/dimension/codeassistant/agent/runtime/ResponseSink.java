package com.dimension.codeassistant.agent.runtime;

@FunctionalInterface
public interface ResponseSink {

    boolean emit(String eventName, Object payload);
}
