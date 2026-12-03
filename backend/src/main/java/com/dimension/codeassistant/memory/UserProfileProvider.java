package com.dimension.codeassistant.memory;

@FunctionalInterface
public interface UserProfileProvider {

    String load(String userId);
}
