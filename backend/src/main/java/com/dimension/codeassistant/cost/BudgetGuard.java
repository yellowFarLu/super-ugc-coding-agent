package com.dimension.codeassistant.cost;

import org.springframework.stereotype.Component;

@Component
public class BudgetGuard {

    public BudgetDecision enforce(TaskBudget budget, BudgetState state, boolean canCompress) {
        if (state.iterationsUsed() >= budget.maxIterations()) {
            return BudgetDecision.stop("iteration limit reached: " + budget.maxIterations());
        }
        if (state.tokensUsed() > budget.maxTokens()) {
            if (canCompress) {
                return BudgetDecision.compress("token budget exceeded: " + state.tokensUsed() + " > " + budget.maxTokens());
            }
            return BudgetDecision.stop("token budget exceeded and compression already applied");
        }
        return BudgetDecision.ok();
    }
}
