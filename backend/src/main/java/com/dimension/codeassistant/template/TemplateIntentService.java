package com.dimension.codeassistant.template;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 从自然语言消息中识别模板意图：命中关键词则推荐对应内置模板。
 * 用于聊天侧"帮我做一个背包"类请求的一键装配引导。
 */
@Service
public class TemplateIntentService {

    private static final Map<String, List<String>> KEYWORDS = Map.ofEntries(
            Map.entry("backpack", List.of("背包")),
            Map.entry("shop", List.of("商店", "商城", "店铺")),
            Map.entry("costume", List.of("换装", "换衣服", "时装", "服装")),
            Map.entry("affection", List.of("好感", "好感度", "亲密度")),
            Map.entry("checkin", List.of("签到", "打卡")),
            Map.entry("custom_name", List.of("自定义姓名", "取名", "改名字", "姓名输入", "主角姓名")),
            Map.entry("gacha", List.of("抽卡", "抽奖", "扭蛋")),
            Map.entry("branch_ending", List.of("分支结局", "分支", "多结局", "结局分支")),
            Map.entry("character_status", List.of("角色状态", "角色属性", "状态变量")),
            Map.entry("dialogue_node", List.of("对话节点", "对话")),
            Map.entry("item_reward", List.of("道具奖励", "发放道具", "给道具"))
    );

    private final TemplateRegistry registry;

    public TemplateIntentService(TemplateRegistry registry) {
        this.registry = registry;
    }

    public List<TemplateDefinition> suggest(String message) {
        if (message == null || message.isBlank()) {
            return List.of();
        }
        List<TemplateDefinition> result = new ArrayList<>();
        for (TemplateDefinition definition : registry.list()) {
            List<String> keywords = KEYWORDS.get(definition.id());
            if (keywords != null && keywords.stream().anyMatch(message::contains)) {
                result.add(definition);
            }
        }
        return result;
    }
}
