package com.dimension.codeassistant.gateway;

import com.dimension.codeassistant.knowledge.governance.ConflictItem;
import com.dimension.codeassistant.knowledge.governance.GovernanceItems;
import com.dimension.codeassistant.knowledge.governance.GovernanceService;
import com.dimension.codeassistant.knowledge.governance.StaleItem;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Task 5：K2 知识治理只读看板端点。
 * <ul>
 *   <li>GET /admin/knowledge/conflicts — 待裁决冲突（wiki-Agent DETECTED 状态），
 *       每条带 recommendedResolution=KEEP_BOTH + annotation=CONFLICT；</li>
 *   <li>GET /admin/knowledge/stale     — 疑似过期知识，按 staleScore 降序。</li>
 * </ul>
 * wiki-Agent 不可达时返回 degraded=true 的空列表（不抛 5xx），前端据此区分"真的空"与"取数失败"。
 */
@RestController
@RequestMapping("/admin/knowledge")
public class GovernanceController {

    private final GovernanceService governanceService;

    public GovernanceController(GovernanceService governanceService) {
        this.governanceService = governanceService;
    }

    @GetMapping("/conflicts")
    public GovernanceItems<ConflictItem> conflicts() {
        return governanceService.conflicts();
    }

    @GetMapping("/stale")
    public GovernanceItems<StaleItem> stale() {
        return governanceService.stale();
    }
}
