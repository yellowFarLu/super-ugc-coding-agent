package com.dimension.codeassistant.scope;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import org.springframework.stereotype.Service;

/**
 * 域外拒答门禁：规则层先判，规则无法结论时交给模型分类。
 * 命中范围外直接返回固定拒答文案，不进入澄清与模型生成；模型不可用时降级放行并留痕。
 */
@Service
public class ScopeGuard {

    public static final String REFUSAL = """
            抱歉，这个问题不在我的能力范围内。我是易次元脚本创作助手，可以帮你：
            - 生成、解读、优化、纠错 Lua/JS 脚本
            - 按截图或 PSD 生成 UI 并写回编辑器
            - 一键装配背包、商店、好感、签到等玩法模板
            你可以把需求描述成与作品脚本相关的问题，我再帮你处理。""";

    private static final String CLASSIFIER_PROMPT = """
            你是范围判定器。易次元脚本创作助手只处理与易次元作品脚本创作相关的问题：Lua/JS 脚本生成与修改、代码解读/优化/纠错、编辑器工程上下文（选区/符号/变量/界面/剧情/玩法）、PSD 或截图转 UI、背包/商店/好感/签到等模板装配、平台 API 与知识库查询。
            与作品脚本创作无关的通用闲聊、生活百科、新闻时事、其他编程语言、法律/医疗/投资等专业建议，一律视为范围外。
            不确定时输出 IN_SCOPE。
            只输出一个词：IN_SCOPE 或 OUT_OF_SCOPE，不要输出其他内容。
            【用户问题】""";

    /**
     * 产品专属语境词：出现即视为在范围内，用于避免“天气系统”“股票玩法”这类创作需求被规则误杀。
     */
    private static final List<String> HARD_ANCHORS = List.of(
            "易次元", "编辑器", "lua", "javascript", "剧情", "界面", "ui", "面板", "按钮", "弹窗",
            "背包", "商店", "道具", "角色", "战斗", "任务", "场景", "模板", "psd", "切图",
            "知识库", "知识文档", "接口文档", "文档", "wiki",
            "立绘", "存档", "读档", "好感", "签到", "抽卡", "装备", "结局", "分支");

    private static final List<String> IN_SCOPE_ANCHORS = concat(HARD_ANCHORS, List.of(
            "脚本", "代码", "函数", "变量", "数组", "循环", "报错", "异常", "工程", "项目",
            "符号", "选区", "素材", "音效", "属性", "等级", "奖励", "接口", "api", "优化",
            "重构", "注释", "回写", "采纳", "版本", "快照", "性能", "测试", "玩法", "游戏"));

    private static final List<Rule> OUT_OF_SCOPE_RULES = List.of(
            new Rule("OTHER_LANGUAGE", Pattern.compile(
                    "(?i)\\bpython\\b|\\bjava(?!script)\\b|\\bc\\+\\+|\\bc#|\\bgolang\\b|\\brust\\b|\\bphp\\b"
                            + "|\\bswift\\b|\\bkotlin\\b|\\breact\\b|\\bvue\\b|\\bspring\\s*boot\\b|\\bnode\\.?js\\b"
                            + "|\\bdocker\\b|\\bkubernetes\\b|\\bk8s\\b|爬虫|算法题|leetcode|微服务|数据库调优")),
            new Rule("PROFESSIONAL_ADVICE", Pattern.compile(
                    "律师|法律咨询|打官司|合同纠纷|怎么治病|吃什么药|病情|诊断书|处方|炒股|买哪只股票"
                            + "|基金推荐|理财建议|报税|贷款怎么")),
            new Rule("CHITCHAT", Pattern.compile(
                    "今天.{0,6}(天气|气温)|天气.{0,4}(如何|怎么样|预报)|(讲|说|来)个?笑话|你(是谁|叫什么|多大了)"
                            + "|陪我聊|无聊")),
            new Rule("NEWS", Pattern.compile(
                    "(最新|今日|今天).{0,4}(新闻|热点|热搜)|时政|娱乐八卦|明星绯闻")),
            new Rule("UNRELATED_WRITING", Pattern.compile(
                    "(帮我写|代写).{0,6}(作文|论文|简历|文案|情书)|翻译成(英文|英语|日语)|做一份?PPT")));

    private final ModelClient modelClient;

    public ScopeGuard(ModelClient modelClient) {
        this.modelClient = modelClient;
    }

    public ScopeDecision evaluate(String message) {
        ScopeDecision rule = ruleVerdict(message);
        if (rule.kind() != ScopeDecision.Kind.UNCERTAIN) {
            return rule;
        }
        return modelVerdict(message);
    }

    /**
     * 规则层：先拦明确域外，再看产品语境词，二者都没有则交给模型层。
     */
    public static ScopeDecision ruleVerdict(String message) {
        String text = normalize(message);
        if (text.isEmpty()) {
            return ScopeDecision.inScope("RULE", "EMPTY");
        }
        boolean hardAnchored = HARD_ANCHORS.stream().anyMatch(text::contains);
        if (!hardAnchored) {
            for (Rule rule : OUT_OF_SCOPE_RULES) {
                if (rule.pattern().matcher(text).find()) {
                    return ScopeDecision.outOfScope("RULE", rule.reason());
                }
            }
        }
        if (IN_SCOPE_ANCHORS.stream().anyMatch(text::contains)) {
            return ScopeDecision.inScope("RULE", "IN_SCOPE_ANCHOR");
        }
        return ScopeDecision.uncertain();
    }

    private ScopeDecision modelVerdict(String message) {
        try {
            String verdict = modelClient.complete(CLASSIFIER_PROMPT + "\n" + message).content();
            String normalized = verdict == null ? "" : verdict.toUpperCase(Locale.ROOT);
            if (normalized.contains("OUT_OF_SCOPE")) {
                return ScopeDecision.outOfScope("MODEL", "MODEL_OUT_OF_SCOPE");
            }
            return ScopeDecision.inScope("MODEL", "MODEL_IN_SCOPE");
        } catch (ModelUnavailableException ex) {
            return ScopeDecision.inScope("DEGRADED", ex.errorCode());
        }
    }

    private static String normalize(String message) {
        return message == null ? "" : message.trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> concat(List<String> first, List<String> second) {
        return java.util.stream.Stream.concat(first.stream(), second.stream()).toList();
    }

    private record Rule(String reason, Pattern pattern) {
    }
}
