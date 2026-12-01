package com.dimension.codeassistant.gateway;

import java.util.List;

import com.dimension.codeassistant.template.TemplateDefinition;
import com.dimension.codeassistant.template.TemplateIntentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 聊天侧模板意图建议：给定用户消息，返回命中的内置模板列表，供前端引导一键装配。
 */
@RestController
@RequestMapping("/api/chat")
public class TemplateSuggestController {

    private final TemplateIntentService templateIntentService;

    public TemplateSuggestController(TemplateIntentService templateIntentService) {
        this.templateIntentService = templateIntentService;
    }

    @GetMapping("/template-suggest")
    public List<TemplateDefinition> suggest(@RequestParam String message) {
        return templateIntentService.suggest(message);
    }
}
