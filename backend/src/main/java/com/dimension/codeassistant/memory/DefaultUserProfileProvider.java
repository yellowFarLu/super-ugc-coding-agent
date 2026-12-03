package com.dimension.codeassistant.memory;

import org.springframework.stereotype.Component;

@Component
public class DefaultUserProfileProvider implements UserProfileProvider {

    private final UserMemoryService userMemoryService;

    public DefaultUserProfileProvider(UserMemoryService userMemoryService) {
        this.userMemoryService = userMemoryService;
    }

    @Override
    public String load(String userId) {
        return userMemoryService.promptFragmentForUser(userId);
    }
}
