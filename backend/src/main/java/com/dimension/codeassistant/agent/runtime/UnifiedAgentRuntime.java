package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentActionParser;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.runtime.TaskCheckpointService.Clarification;
import com.dimension.codeassistant.agent.runtime.TaskCheckpointService.CompletedAction;
import com.dimension.codeassistant.agent.runtime.TaskCheckpointService.RuntimeCheckpoint;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.AgentTaskView;
import com.dimension.codeassistant.agent.task.DocumentSource;
import com.dimension.codeassistant.agent.task.ProductDocument;
import com.dimension.codeassistant.agent.task.ProductDocumentService;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.agent.tool.AgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolExecutionContext;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.clarify.ClarifyCard;
import com.dimension.codeassistant.memory.AssembledPrompt;
import com.dimension.codeassistant.memory.MemoryDiagnostics;
import com.dimension.codeassistant.memory.MemoryExtractionService;
import com.dimension.codeassistant.memory.MemoryQuery;
import com.dimension.codeassistant.memory.PromptRequest;
import com.dimension.codeassistant.memory.ShortTermTurn;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.memory.handoff.HandoffSnapshot;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.memory.history.HistoricalEventExtractionService;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.orchestration.CodeBlockExtractor;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.orchestration.PromptRules;
import com.dimension.codeassistant.scope.ScopeDecision;
import com.dimension.codeassistant.scope.ScopeGuard;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.taskplan.TaskStateMachine;
import com.dimension.codeassistant.tool.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class UnifiedAgentRuntime {

    public static final String SIDE_EFFECT_DEGRADED = "SIDE_EFFECT_DEGRADED";

    private static final Logger log = LoggerFactory.getLogger(UnifiedAgentRuntime.class);
    private static final int FINAL_DELTA_CHARS = 32;
    private static final int CONTINUATION_EXCERPT_CHARS = 2000;
    private static final Pattern SHORT_CONFIRMATION = Pattern.compile(
            "^(需要|要|好的|好|可以|行|继续|嗯+|对|是的|没问题|同意|ok|okay|yes)\\s*[。.!！~～]*$",
            Pattern.CASE_INSENSITIVE);

    private final AgentTaskStore taskStore;
    private final SessionService sessionService;
    private final ScopeGuard scopeGuard;
    private final AgentModelService modelService;
    private final ToolGateway toolGateway;
    private final List<AgentTool> tools;
    private final TaskCheckpointService checkpointService;
    private final AgentExecutionStore executionStore;
    private final HandoffStore handoffStore;
    private final ShortTermTurnStore turnStore;
    private final MemoryExtractionService memoryExtractionService;
    private final HistoricalEventExtractionService historicalExtractionService;
    private final ProductDocumentService productDocumentService;
    private final ObjectMapper objectMapper;
    private final int maxModelTurns;
    private final int executionLeaseSeconds;

    public UnifiedAgentRuntime(AgentTaskStore taskStore, SessionService sessionService, ScopeGuard scopeGuard,
                               AgentModelService modelService, ToolGateway toolGateway, List<AgentTool> tools,
                               TaskCheckpointService checkpointService, AgentExecutionStore executionStore,
                               HandoffStore handoffStore,
                               ShortTermTurnStore turnStore, MemoryExtractionService memoryExtractionService,
                               HistoricalEventExtractionService historicalExtractionService,
                               ProductDocumentService productDocumentService,
                               ObjectMapper objectMapper,
                               @Value("${assistant.agent.max-model-turns:12}") int maxModelTurns,
                               @Value("${assistant.agent.execution-lease-seconds:60}") int executionLeaseSeconds) {
        this.taskStore = taskStore;
        this.sessionService = sessionService;
        this.scopeGuard = scopeGuard;
        this.modelService = modelService;
        this.toolGateway = toolGateway;
        this.tools = List.copyOf(tools);
        this.checkpointService = checkpointService;
        this.executionStore = executionStore;
        this.handoffStore = handoffStore;
        this.turnStore = turnStore;
        this.memoryExtractionService = memoryExtractionService;
        this.historicalExtractionService = historicalExtractionService;
        this.productDocumentService = productDocumentService;
        this.objectMapper = objectMapper;
        this.maxModelTurns = maxModelTurns;
        this.executionLeaseSeconds = executionLeaseSeconds;
    }

    public TaskResult start(StartTask command, ResponseSink sink) {
        if (command.isolated()) {
            return startIsolated(command, sink);
        }
        Execution execution = taskStore.withSessionLock(command.sessionId(), () -> {
            String userId = requireSessionUser(command.sessionId());
            AgentTask task = taskStore.create(newId(), command.sessionId(), userId,
                    command.source(), command.message());
            Context context = new Context(RuntimeCheckpoint.initial(command, newId(),
                    continuationInput(userId, command.sessionId(), command.message())));
            sessionService.appendMessage(command.sessionId(), "USER", command.message(), command.image());
            appendEvent(task, "ASK", "OK", null, context.turnId, 0);
            return new Execution(task, context, null, 0);
        });
        AgentTask task = execution.task();
        Context context = execution.context();
        try {
            checkpointService.save(task, 0, TaskState.PENDING, context.snapshot(), null);
        } catch (RuntimeException ex) {
            return failTask(task, context, 0, ex, sink);
        }
        if (!emitMeta(sink, task, context)) {
            ExecutionLease lease = executionStore.claimStart(task.taskId(), newOwner(), executionLeaseSeconds);
            return suspend(task, context, lease, "客户端已断开，任务已保存", sink);
        }
        ExecutionLease lease = executionStore.claimStart(task.taskId(), newOwner(), executionLeaseSeconds);
        var evaluation = scopeGuard.evaluate(command.message());
        emitScope(sink, evaluation);
        if (evaluation.outOfScope()) {
            return executeSafely(() -> completeFinal(task, context, lease, ScopeGuard.REFUSAL, sink, true), sink);
        }
        return executeSafely(() -> run(task, context, lease, false, sink), sink);
    }

    /**
     * 隔离任务：任务/检查点/事件照常持久化，但不占用聊天任务槽位，也不参与聊天记忆写入。
     * 编辑器动作只产出纯文本补全，不跑范围守卫、不提供工具、不进入等待确认。
     */
    private TaskResult startIsolated(StartTask command, ResponseSink sink) {
        String userId = isolatedUserId(command.sessionId());
        String taskSessionId = isolatedTaskSession(command.source());
        String message = command.message() == null ? "" : command.message();
        Execution execution = taskStore.withSessionLock(taskSessionId, () -> {
            AgentTask task = taskStore.create(newId(), taskSessionId, userId, command.source(), message);
            Context context = new Context(RuntimeCheckpoint.initial(command, newId()));
            appendEvent(task, "ASK", "OK", null, context.turnId, 0);
            return new Execution(task, context, null, 0);
        });
        AgentTask task = execution.task();
        Context context = execution.context();
        try {
            checkpointService.save(task, 0, TaskState.PENDING, context.snapshot(), null);
        } catch (RuntimeException ex) {
            return failTask(task, context, 0, ex, sink);
        }
        if (!emitMeta(sink, task, context)) {
            ExecutionLease lease = executionStore.claimStart(task.taskId(), newOwner(), executionLeaseSeconds);
            return suspend(task, context, lease, "客户端已断开，任务已保存", sink);
        }
        ExecutionLease lease = executionStore.claimStart(task.taskId(), newOwner(), executionLeaseSeconds);
        return executeSafely(() -> runIsolated(task, context, lease, sink), sink);
    }

    private TaskResult runIsolated(AgentTask task, Context context, ExecutionLease lease, ResponseSink sink) {
        executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
        AssembledPrompt assembled = modelService.assemble(isolatedPromptRequest(task, context));
        emitMemoryLoad(task, context, assembled);
        if (context.modelTurns >= maxModelTurns) {
            return suspend(task, context, lease, "模型总轮次已达到 " + maxModelTurns + "，任务已挂起", sink);
        }
        context.modelTurns++;
        ModelClient.Completion completion;
        try {
            completion = modelService.completeText(assembled, context.image);
        } catch (ModelUnavailableException ex) {
            executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
            appendEvent(task, "ERROR", "ERROR", ex.errorCode(), context.turnId, context.nextStep);
            emitModelError(sink, ex.errorCode());
            return suspend(task, context, lease, "模型暂时不可用，任务已挂起: " + ex.errorCode(), sink);
        }
        context.modelCompleted = true;
        context.lastUsage = completion == null ? null : completion.usage();
        return completeFinal(task, context, lease, completion == null ? "" : completion.content(), sink, false, true);
    }

    public TaskResult answer(AnswerQuestion command, ResponseSink sink) {
        AnswerPlan plan = taskStore.withSessionLock(command.sessionId(), () -> {
            AgentTask task = owned(command.taskId(), command.sessionId());
            requireSessionUser(command.sessionId());
            if (task.state() == TaskState.WAITING_CONFIRM && task.waitReason() == WaitReason.QUESTION) {
                requireHandoff(task);
                Context context = new Context(checkpointService.requireLatest(task.taskId()));
                if (context.pendingQuestion == null) {
                    throw new IllegalStateException("追问回答与任务检查点不匹配");
                }
                context.pendingActions.clear();
                context.clarifications.add(new Clarification(context.pendingQuestion, command.answer()));
                context.pendingQuestion = null;
                context.currentUserInput = command.answer();
                context.turnId = newId();
                context.protocolError = null;
                if (command.projectContext() != null) {
                    context.projectContext = command.projectContext();
                }
                int answerStep = context.nextStep++;
                context.completedActions.add(new CompletedAction(answerStep, "ANSWER", "用户已回答"));
                return new AnswerPlan(task, context, answerStep, false);
            }
            if (task.state() == TaskState.WAITING_CONFIRM && task.waitReason() == WaitReason.DOCUMENT) {
                requireHandoff(task);
                productDocumentService.invalidate(task.taskId());
                Context context = new Context(checkpointService.requireLatest(task.taskId()));
                context.pendingActions.clear();
                context.clarifications.add(new Clarification("用户要求修改产品文档", command.answer()));
                context.pendingQuestion = null;
                context.currentUserInput = command.answer();
                context.turnId = newId();
                context.protocolError = null;
                if (command.projectContext() != null) {
                    context.projectContext = command.projectContext();
                }
                int revisionStep = context.nextStep++;
                context.completedActions.add(new CompletedAction(revisionStep, "DOCUMENT_REVISION", "用户要求修改产品文档"));
                return new AnswerPlan(task, context, revisionStep, true);
            }
            throw new IllegalStateException("任务当前不接受追问回答: " + task.state() + "/" + task.waitReason());
        });
        Context context = plan.context();
        int answerStep = plan.step();
        ExecutionLease lease = taskStore.withSessionLock(command.sessionId(), () -> {
            AgentTask task = owned(command.taskId(), command.sessionId());
            requireSessionUser(command.sessionId());
            boolean waitingQuestion = task.state() == TaskState.WAITING_CONFIRM
                    && task.waitReason() == WaitReason.QUESTION;
            boolean waitingDocument = task.state() == TaskState.WAITING_CONFIRM
                    && task.waitReason() == WaitReason.DOCUMENT;
            if ((!plan.revision() && !waitingQuestion) || (plan.revision() && !waitingDocument)) {
                throw new IllegalStateException("任务当前不接受追问回答: " + task.state() + "/" + task.waitReason());
            }
            sessionService.appendMessage(command.sessionId(), "USER", command.answer());
            ExecutionLease claimed = plan.revision()
                    ? executionStore.claimConfirm(task.taskId(), newOwner(), executionLeaseSeconds,
                            WaitReason.DOCUMENT.name())
                    : executionStore.claimAnswer(task.taskId(), newOwner(), executionLeaseSeconds);
            appendEvent(task, "RESUME", "OK", null, context.turnId, answerStep);
            return claimed;
        });
        AgentTask claimed = owned(command.taskId(), command.sessionId());
        if (!emitMeta(sink, claimed, context)) {
            return suspend(claimed, context, lease, "客户端已断开，任务已保存", sink);
        }
        var evaluation = scopeGuard.evaluate(command.answer());
        emitScope(sink, evaluation);
        try {
            checkpointService.saveFenced(claimed, lease, answerStep, TaskState.WAITING_CONFIRM,
                    context.snapshot(), plan.revision() ? "REVISION_RECEIVED" : "ANSWER_RECEIVED");
        } catch (ExecutionFencedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            return failTask(claimed, context, answerStep, ex, sink);
        }
        if (evaluation.outOfScope()) {
            return executeSafely(() -> completeFinal(claimed, context, lease, ScopeGuard.REFUSAL, sink, true), sink);
        }
        return executeSafely(() -> run(claimed, context, lease, true, sink), sink);
    }

    public TaskResult confirmDocument(ConfirmDocument command, ResponseSink sink) {
        AgentTask ownedTask = owned(command.taskId(), command.sessionId());
        requireSessionUser(command.sessionId());
        if (ownedTask.state() != TaskState.WAITING_CONFIRM || ownedTask.waitReason() != WaitReason.DOCUMENT) {
            return currentResult(alreadyConfirmedOrReject(ownedTask, command.documentVersion()).task(), sink);
        }
        requireHandoff(ownedTask);
        productDocumentService.confirm(command.taskId(), command.sessionId(), command.documentVersion());
        Execution prepared = taskStore.withSessionLock(command.sessionId(), () -> {
            AgentTask task = owned(command.taskId(), command.sessionId());
            if (task.state() != TaskState.WAITING_CONFIRM || task.waitReason() != WaitReason.DOCUMENT) {
                return new Execution(task, null, null, task.currentStep());
            }
            Context context = new Context(checkpointService.requireLatest(task.taskId()));
            ExecutionLease lease = executionStore.claimConfirm(task.taskId(), newOwner(),
                    executionLeaseSeconds, WaitReason.DOCUMENT.name());
            int step = Math.max(0, context.nextStep - 1);
            appendEvent(task, "DOCUMENT_CONFIRMED", "OK", null, context.turnId, step,
                    command.documentVersion());
            return new Execution(task, context, lease, step);
        });
        if (prepared.lease() == null) {
            return currentResult(prepared.task(), sink);
        }
        TaskResult checkpointFailure = saveResumeCheckpoint(prepared, sink);
        if (checkpointFailure != null) {
            return checkpointFailure;
        }
        return executeSafely(() -> run(prepared.task(), prepared.context(), prepared.lease(), true, sink), sink);
    }

    public TaskResult confirmPermission(ConfirmPermission command, ResponseSink sink) {
        AgentTask ownedTask = owned(command.taskId(), command.sessionId());
        requireSessionUser(command.sessionId());
        if (ownedTask.state() != TaskState.WAITING_CONFIRM || ownedTask.waitReason() != WaitReason.PERMISSION) {
            return currentResult(ownedTask, sink);
        }
        requireHandoff(ownedTask);
        Context pendingContext = new Context(checkpointService.requireLatest(ownedTask.taskId()));
        int pendingStep = pendingContext.nextStep - 1;
        if (pendingContext.pendingActions.isEmpty()
                || pendingContext.pendingActions.get(0).type() != AgentAction.Type.TOOL_CALL
                || !("step-" + pendingStep).equals(command.stepId())) {
            throw new IllegalStateException("权限确认与待执行步骤不匹配: " + command.stepId());
        }
        Execution prepared = taskStore.withSessionLock(command.sessionId(), () -> {
            AgentTask task = owned(command.taskId(), command.sessionId());
            if (task.state() != TaskState.WAITING_CONFIRM || task.waitReason() != WaitReason.PERMISSION) {
                return new Execution(task, null, null, task.currentStep());
            }
            ExecutionLease lease = executionStore.claimConfirm(task.taskId(), newOwner(),
                    executionLeaseSeconds, WaitReason.PERMISSION.name());
            appendEvent(task, "PERMISSION_CONFIRMED", "OK", null, pendingContext.turnId, pendingStep);
            return new Execution(task, pendingContext, lease, pendingStep);
        });
        if (prepared.lease() == null) {
            return currentResult(prepared.task(), sink);
        }
        TaskResult checkpointFailure = saveResumeCheckpoint(prepared, sink);
        if (checkpointFailure != null) {
            return checkpointFailure;
        }
        return executeSafely(() -> runApprovedTool(prepared.task(), prepared.context(), prepared.lease(), sink), sink);
    }

    public TaskResult resume(ResumeTask command, ResponseSink sink) {
        Execution execution = taskStore.withSessionLock(command.sessionId(), () -> {
            AgentTask task = owned(command.taskId(), command.sessionId());
            requireSessionUser(command.sessionId());
            if (task.state() == TaskState.CANCELLED) {
                throw new IllegalStateException("任务已取消，不可恢复");
            }
            if (TaskStateMachine.isTerminal(task.state())) {
                throw new IllegalStateException("任务终态不可恢复: " + task.state());
            }
            if (task.state() != TaskState.SUSPENDED && task.state() != TaskState.RUNNING) {
                throw new IllegalStateException("仅挂起或失租任务可恢复: " + task.state());
            }
            requireHandoff(task);
            Context context = new Context(checkpointService.requireLatest(task.taskId()));
            ExecutionLease lease = executionStore.claimResume(task.taskId(), newOwner(), executionLeaseSeconds);
            appendEvent(task, "RESUME", "OK", null, context.turnId, Math.max(0, context.nextStep - 1));
            return new Execution(task, context, lease, Math.max(0, context.nextStep - 1));
        });
        if (!executionStore.startedWrites(command.taskId()).isEmpty()) {
            return suspend(execution.task(), execution.context(), execution.lease(),
                    "工具完成状态未知，禁止自动重放", sink);
        }
        return executeSafely(() -> run(execution.task(), execution.context(), execution.lease(), true, sink), sink);
    }

    public AgentTask cancel(CancelTask command) {
        return taskStore.withSessionLock(command.sessionId(), () -> {
            AgentTask task = owned(command.taskId(), command.sessionId());
            requireSessionUser(command.sessionId());
            if (task.state() == TaskState.CANCELLED) {
                return task;
            }
            AgentTask cancelled = taskStore.transition(task.taskId(), TaskEvent.CANCEL, null, task.currentStep());
            appendEvent(cancelled, "CANCEL", "OK", null, null, task.currentStep());
            return cancelled;
        });
    }

    private TaskResult run(AgentTask task, Context context, ExecutionLease lease,
                           boolean recovery, ResponseSink sink) {
        sink.emit("task", view(task));
        try {
            return loop(task, context, lease, recovery, sink);
        } catch (ExecutionFencedException ex) {
            AgentTask latest = owned(task.taskId(), task.sessionId());
            if (latest.state() == TaskState.CANCELLED) {
                return cancelledResult(latest, context, sink);
            }
            throw ex;
        }
    }

    private TaskResult loop(AgentTask task, Context context, ExecutionLease lease,
                            boolean recovery, ResponseSink sink) {
        while (true) {
            executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
            AssembledPrompt assembled = modelService.assemble(promptRequest(task, context));
            emitMemoryLoad(task, context, assembled);
            boolean recoveryAllowed = assembled.memory().diagnostics().recoveryAllowed();
            if (recovery && !recoveryAllowed) {
                suspend(task, context, lease, "交接或检查点记忆降级，任务已安全挂起", sink);
                throw new IllegalStateException("交接或检查点记忆降级，禁止恢复");
            }
            if (context.pendingActions.isEmpty()) {
                executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
                if (context.modelTurns >= maxModelTurns) {
                    return suspend(task, context, lease, "模型总轮次已达到 " + maxModelTurns + "，任务已挂起", sink);
                }
                context.modelTurns++;
                AgentModelResponse response;
                try {
                    response = modelService.complete(assembled, context.image, toolGateway.listSchemas());
                } catch (AgentActionParser.ParseException ex) {
                    executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
                    if (protocolFailed(context, ex.getMessage())) {
                        appendEvent(task, "ERROR", "ERROR", "MODEL_PROTOCOL_ERROR", context.turnId, context.nextStep);
                        return suspend(task, context, lease, "模型输出连续非法，最多修正 2 次后仍失败", sink);
                    }
                    continue;
                } catch (ModelUnavailableException ex) {
                    executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
                    appendEvent(task, "ERROR", "ERROR", ex.errorCode(), context.turnId, context.nextStep);
                    emitModelError(sink, ex.errorCode());
                    return suspend(task, context, lease, "模型暂时不可用，任务已挂起: " + ex.errorCode(), sink);
                }
                context.modelCompleted = true;
                context.lastUsage = response == null ? null : response.usage();
                executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
                if (response == null || response.actions() == null || response.actions().isEmpty()) {
                    if (protocolFailed(context, "模型未返回动作")) {
                        appendEvent(task, "ERROR", "ERROR", "MODEL_PROTOCOL_ERROR", context.turnId, context.nextStep);
                        return suspend(task, context, lease, "模型输出连续非法，最多修正 2 次后仍失败", sink);
                    }
                    continue;
                }
                context.protocolCorrections = 0;
                context.protocolError = null;
                context.pendingActions.addAll(response.actions());
                appendEvent(task, "MODEL_OUTPUT", "OK", null, context.turnId, context.nextStep);
                saveCheckpoint(task, context, lease, context.nextStep, TaskState.RUNNING, null);
            }
            while (!context.pendingActions.isEmpty()) {
                executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
                AgentAction action = context.pendingActions.get(0);
                switch (action.type()) {
                    case ASK_USER -> {
                        return askUser(task, context, lease, action, sink);
                    }
                    case KNOWLEDGE_SEARCH -> {
                        ToolResult result = executeKnowledge(task, context, lease, action, sink);
                        if (result == null) {
                            return suspend(task, context, lease, "客户端已断开，任务已保存", sink);
                        }
                    }
                    case TOOL_CALL -> {
                        ToolResult result = executeBusinessTool(task, context, lease, action, recoveryAllowed);
                        if (result.status() == ToolResult.Status.WAITING) {
                            return waitForPermission(task, context, lease, result, sink);
                        }
                        if (ToolGateway.TOOL_TIMEOUT.equals(result.errorCode())) {
                            appendEvent(task, "ERROR", "ERROR", result.errorCode(), context.turnId, context.nextStep);
                            return suspend(task, context, lease, "工具完成状态未知，禁止自动重试", sink);
                        }
                    }
                    case PRESENT_PRODUCT_DOCUMENT -> {
                        TaskResult waiting = presentDocument(task, context, lease, action, sink);
                        if (waiting != null) {
                            return waiting;
                        }
                    }
                    case FINAL_RESPONSE -> {
                        return completeFinal(task, context, lease, action.content(), sink, false);
                    }
                }
            }
        }
    }

    private TaskResult executeSafely(Supplier<TaskResult> action, ResponseSink sink) {
        try {
            return action.get();
        } catch (TaskFailedException ex) {
            return failTask(ex.task, ex.context, ex.step, (RuntimeException) ex.getCause(), sink);
        }
    }

    private TaskResult failTask(AgentTask task, Context context, int step, RuntimeException cause,
                                ResponseSink sink) {
        AgentTask failed;
        try {
            failed = taskStore.transition(task.taskId(), TaskEvent.FAIL, null, step);
        } catch (RuntimeException transitionEx) {
            throw new IllegalStateException("任务状态持久化失败且无法记录失败状态: " + task.taskId(), cause);
        }
        appendEvent(failed, "FAIL", "ERROR", "TASK_PERSISTENCE_FAILED", context.turnId, step);
        appendEvent(failed, "ERROR", "ERROR", "TASK_PERSISTENCE_FAILED", context.turnId, step);
        // 失败路径 best-effort 存可诊断检查点；检查点存储本身可能已不可用，事件流是权威诊断，
        // 二次写入失败不得中断失败流程（既有 checkpoint/handoff 写失败单测依赖此处吞异常）。
        try {
            checkpointService.save(task, step, TaskState.FAILED, context.snapshot(), null);
        } catch (RuntimeException ignored) {
            log.warn("failTask diagnostic checkpoint save skipped taskId={} step={} error={}",
                    task.taskId(), step, ignored.toString());
        }
        TaskResult result = new TaskResult(task.taskId(), context.turnId, failed.state(), null,
                "任务状态持久化失败 [TASK_PERSISTENCE_FAILED]: " + cause.getMessage(), List.of(), null, view(failed));
        sink.emit("task", view(failed));
        sink.emit("done", result);
        return result;
    }

    private TaskResult cancelledResult(AgentTask task, Context context, ResponseSink sink) {
        AgentTask cancelled = owned(task.taskId(), task.sessionId());
        TaskResult result = new TaskResult(cancelled.taskId(), context.turnId, cancelled.state(), null,
                "任务已取消", List.of(), null, view(cancelled));
        sink.emit("task", view(cancelled));
        sink.emit("done", result);
        return result;
    }

    private ToolResult executeKnowledge(AgentTask task, Context context, ExecutionLease lease,
                                        AgentAction action, ResponseSink sink) {
        if (!sink.emit("knowledge", Map.of("status", "searching"))) {
            return null;
        }
        AgentTool tool = requireTool("knowledge_search");
        int step = context.nextStep++;
        ToolResult result = toolGateway.execute(tool, new ToolCommand(task.taskId(), "step-" + step,
                        action.arguments()), executionContext(task));
        context.pendingActions.remove(0);
        recordTool(task, context, lease, step, "KNOWLEDGE_SEARCH", action.toolName(), result);
        appendEvent(task, "KNOWLEDGE_SEARCH", result.status().name(), result.errorCode(), context.turnId, step);
        int count = result.structuredData() == null ? 0 : result.structuredData().path("sources").size();
        Map<String, Object> event = result.status() == ToolResult.Status.OK
                ? Map.of("status", "completed", "count", count)
                : Map.of("status", "degraded", "count", 0,
                        "message", result.content() == null ? "知识检索暂时失败" : result.content());
        if (!sink.emit("knowledge", event)) {
            return null;
        }
        return result;
    }

    private ToolResult executeBusinessTool(AgentTask task, Context context, ExecutionLease lease,
                                           AgentAction action, boolean recoveryAllowed) {
        AgentTool tool = requireTool(action.toolName());
        int step = context.nextStep++;
        ToolResult result;
        boolean write = tool.permission() != ToolPermission.READ;
        if (write && !recoveryAllowed) {
            result = new ToolResult(ToolResult.Status.FAILED,
                    "交接或检查点记忆降级，已阻止副作用工具执行", null, SIDE_EFFECT_DEGRADED);
            appendEvent(task, "TOOL_CALL", "BLOCKED", SIDE_EFFECT_DEGRADED, context.turnId, step);
        } else if (write) {
            executionStore.claimWrite(task.taskId(), step, tool.name(), lease);
            result = toolGateway.execute(tool, new ToolCommand(task.taskId(), "step-" + step,
                    action.arguments()), executionContext(task));
            if (invoked(result)) {
                executionStore.completeWrite(task.taskId(), step, lease);
            } else {
                executionStore.releaseWrite(task.taskId(), step, lease);
            }
        } else {
            result = toolGateway.execute(tool, new ToolCommand(task.taskId(), "step-" + step,
                    action.arguments()), executionContext(task));
        }
        if (result.status() == ToolResult.Status.WAITING) {
            saveCheckpoint(task, context, lease, step, TaskState.RUNNING, null);
            return result;
        }
        context.pendingActions.remove(0);
        recordTool(task, context, lease, step, "TOOL_CALL", action.toolName(), result);
        return result;
    }

    private static boolean invoked(ToolResult result) {
        return switch (result.status()) {
            case OK -> true;
            case FAILED -> !ToolGateway.INVALID_ARGUMENTS.equals(result.errorCode())
                    && !ToolGateway.DOCUMENT_CONFIRMATION_REQUIRED.equals(result.errorCode());
            case WAITING, DENIED -> false;
        };
    }

    private void saveCheckpoint(AgentTask task, Context context, ExecutionLease lease, int step,
                                TaskState state, String waitingReason) {
        try {
            checkpointService.saveFenced(task, lease, step, state, context.snapshot(), waitingReason);
        } catch (ExecutionFencedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new TaskFailedException(task, context, step, ex);
        }
    }

    private void recordTool(AgentTask task, Context context, ExecutionLease lease, int step, String type,
                            String toolName, ToolResult result) {
        context.toolResults.add(result);
        context.completedActions.add(new CompletedAction(step, type, toolName + ":" + result.status()));
        saveCheckpoint(task, context, lease, step, TaskState.RUNNING, null);
    }

    private TaskResult presentDocument(AgentTask task, Context context, ExecutionLease lease,
                                       AgentAction action, ResponseSink sink) {
        int step = context.nextStep++;
        ProductDocument document;
        try {
            document = productDocumentService.present(task.taskId(), text(action.arguments(), "markdown"),
                    documentSources(action.arguments().path("sources")),
                    textList(action.arguments().path("assumptions")));
        } catch (ProductDocumentService.IncompleteDocumentException ex) {
            context.pendingActions.remove(0);
            ToolResult result = new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null,
                    "DOCUMENT_INCOMPLETE");
            recordTool(task, context, lease, step, "PRESENT_PRODUCT_DOCUMENT", "present_product_document", result);
            appendEvent(task, "DOCUMENT", "FAILED", "DOCUMENT_INCOMPLETE", context.turnId, step);
            return null;
        } catch (ExecutionFencedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new TaskFailedException(task, context, step, ex);
        }
        context.pendingActions.remove(0);
        context.completedActions.add(new CompletedAction(step, "PRESENT_PRODUCT_DOCUMENT",
                "v" + document.version()));
        appendEvent(task, "REQUIREMENT_ENRICHED", "OK", null, context.turnId, step, document.version());
        saveCheckpoint(task, context, lease, step, TaskState.WAITING_CONFIRM,
                "等待确认产品文档 v" + document.version());
        AgentTask waiting = taskStore.transition(task.taskId(), TaskEvent.CLARIFY, WaitReason.DOCUMENT, step);
        appendEvent(waiting, "DOCUMENT", "WAITING", null, context.turnId, step, document.version());
        TaskResult result = new TaskResult(task.taskId(), context.turnId, waiting.state(),
                WaitReason.DOCUMENT, document.markdown(), List.of(), null, view(waiting));
        sink.emit("document", documentPayload(task, context, document));
        sink.emit("task", result.taskView());
        sink.emit("done", result);
        return result;
    }

    private Map<String, Object> documentPayload(AgentTask task, Context context, ProductDocument document) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", task.taskId());
        payload.put("turnId", context.turnId);
        payload.put("version", document.version());
        payload.put("markdown", document.markdown());
        payload.put("sources", document.sources());
        payload.put("assumptions", document.assumptions());
        payload.put("status", "WAITING_CONFIRM");
        return payload;
    }

    private static List<DocumentSource> documentSources(JsonNode node) {
        List<DocumentSource> sources = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return sources;
        }
        for (JsonNode source : node) {
            sources.add(new DocumentSource(
                    text(source, "docId"),
                    text(source, "filename"),
                    source.path("versionNo").isNumber() ? source.path("versionNo").asInt() : null,
                    source.path("pageNo").isNumber() ? source.path("pageNo").asInt() : null,
                    text(source, "snippet")));
        }
        return sources;
    }

    private static List<String> textList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode value : node) {
                if (value.isTextual() && !value.textValue().isBlank()) {
                    values.add(value.textValue());
                }
            }
        }
        return values;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value == null || value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private TaskResult askUser(AgentTask task, Context context, ExecutionLease lease,
                               AgentAction action, ResponseSink sink) {
        int step = context.nextStep++;
        String question = action.content();
        context.pendingActions.clear();
        context.pendingQuestion = question;
        context.completedActions.add(new CompletedAction(step, "ASK_USER", "等待用户回答"));
        saveCheckpoint(task, context, lease, step, TaskState.WAITING_CONFIRM, question);
        sessionService.appendMessage(task.sessionId(), "ASSISTANT", question);
        appendTurn(task, context, question, step);
        AgentTask waiting = taskStore.transition(task.taskId(), TaskEvent.CLARIFY, WaitReason.QUESTION, step);
        appendEvent(waiting, "CLARIFY", "WAITING", null, context.turnId, step);
        ClarifyCard clarify = new ClarifyCard(task.sessionId(), context.turnId,
                List.of(question), List.of(), false);
        TaskResult result = new TaskResult(task.taskId(), context.turnId, waiting.state(), waiting.waitReason(),
                question, List.of(), clarify, view(waiting));
        sink.emit("task", result.taskView());
        sink.emit("clarify", clarify);
        sink.emit("done", result);
        return result;
    }

    private TaskResult waitForPermission(AgentTask task, Context context, ExecutionLease lease,
                                         ToolResult result, ResponseSink sink) {
        int step = Math.max(0, context.nextStep - 1);
        saveCheckpoint(task, context, lease, step, TaskState.WAITING_CONFIRM, result.content());
        AgentTask waiting = taskStore.transition(task.taskId(), TaskEvent.CLARIFY, WaitReason.PERMISSION, step);
        TaskResult taskResult = new TaskResult(task.taskId(), context.turnId, waiting.state(), waiting.waitReason(),
                result.content(), List.of(), null, view(waiting));
        Map<String, Object> permission = new LinkedHashMap<>();
        permission.put("taskId", task.taskId());
        permission.put("turnId", context.turnId);
        permission.put("stepId", "step-" + step);
        permission.put("reason", result.content());
        sink.emit("permission", permission);
        sink.emit("task", taskResult.taskView());
        sink.emit("done", taskResult);
        return taskResult;
    }

    private TaskResult completeFinal(AgentTask task, Context context, ExecutionLease lease,
                                     String content, ResponseSink sink, boolean scopeRefusal) {
        return completeFinal(task, context, lease, content, sink, scopeRefusal, false);
    }

    private TaskResult completeFinal(AgentTask task, Context context, ExecutionLease lease,
                                     String content, ResponseSink sink, boolean scopeRefusal, boolean isolated) {
        String answer = content == null ? "" : content;
        executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
        for (int offset = 0; offset < answer.length(); offset += FINAL_DELTA_CHARS) {
            String delta = answer.substring(offset, Math.min(answer.length(), offset + FINAL_DELTA_CHARS));
            if (!sink.emit("delta", Map.of("text", delta))) {
                return suspend(task, context, lease, "客户端已断开，完整回答尚未保存", sink);
            }
        }
        executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
        if (!context.pendingActions.isEmpty()) {
            context.pendingActions.remove(0);
        }
        int step = context.nextStep++;
        context.completedActions.add(new CompletedAction(step, "FINAL_RESPONSE", "最终回答已完整保存"));
        try {
            checkpointService.completeFenced(task, lease, step, context.snapshot(), answer, !isolated);
        } catch (ExecutionFencedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new TaskFailedException(task, context, step, ex);
        }
        AgentTask completed = owned(task.taskId(), task.sessionId());
        if (!scopeRefusal && !isolated) {
            appendTurn(task, context, answer, step);
            memoryExtractionService.enqueue(task.sessionId(), context.turnId, context.currentUserInput, answer);
            historicalExtractionService.enqueue(task.taskId(), task.userId(), task.sessionId(), context.projectId);
            appendEvent(completed, "MEMORY_WRITE", "OK", null, context.turnId, step, null,
                    objectMapper.createObjectNode().put("kind", "EXTRACTION").put("count", 2));
        }
        appendEvent(completed, "COMPLETE", "OK", null, context.turnId, step);
        TaskResult result = new TaskResult(task.taskId(), context.turnId, completed.state(), null,
                answer, CodeBlockExtractor.extract(answer), null, view(completed));
        if (context.modelCompleted) {
            emitModelSuccess(sink, context.lastUsage);
        }
        sink.emit("task", result.taskView());
        sink.emit("done", result);
        return result;
    }

    private TaskResult suspend(AgentTask task, Context context, ExecutionLease lease,
                               String reason, ResponseSink sink) {
        int step = context.nextStep;
        saveCheckpoint(task, context, lease, step, TaskState.SUSPENDED, reason);
        AgentTask suspended = taskStore.transition(task.taskId(), TaskEvent.SUSPEND, null, step);
        appendEvent(suspended, "SUSPEND", "WAITING", null, context.turnId, step);
        TaskResult result = new TaskResult(task.taskId(), context.turnId, suspended.state(), null,
                reason, List.of(), null, view(suspended));
        if (sink.emit("task", result.taskView())) {
            sink.emit("done", result);
        }
        return result;
    }

    private TaskResult saveResumeCheckpoint(Execution prepared, ResponseSink sink) {
        try {
            checkpointService.saveFenced(prepared.task(), prepared.lease(), prepared.step(), TaskState.RUNNING,
                    prepared.context().snapshot(), null);
            return null;
        } catch (ExecutionFencedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            return failTask(prepared.task(), prepared.context(), prepared.step(), ex, sink);
        }
    }

    private Execution alreadyConfirmedOrReject(AgentTask task, int version) {
        try {
            productDocumentService.requireConfirmed(task.taskId(), version);
            return new Execution(task, null, null, task.currentStep());
        } catch (ProductDocumentService.DocumentNotConfirmedException ex) {
            throw new ProductDocumentService.DocumentVersionConflictException(
                    "DOCUMENT_VERSION_CONFLICT: 任务当前不接受版本 " + version + " 的确认（" + task.state() + "）");
        }
    }

    private TaskResult currentResult(AgentTask task, ResponseSink sink) {
        String turnId = null;
        try {
            turnId = checkpointService.requireLatest(task.taskId()).currentTurnId();
        } catch (RuntimeException ignored) {
            // 幂等重放只需要当前任务视图，不因检查点读取失败而重复执行任务。
        }
        TaskResult result = new TaskResult(task.taskId(), turnId, task.state(), task.waitReason(),
                null, List.of(), null, view(task));
        sink.emit("task", result.taskView());
        sink.emit("done", result);
        return result;
    }

    private TaskResult runApprovedTool(AgentTask task, Context context, ExecutionLease lease, ResponseSink sink) {
        executionStore.renew(task.taskId(), lease, executionLeaseSeconds);
        if (context.pendingActions.isEmpty()) {
            throw new IllegalStateException("权限确认后待执行动作缺失");
        }
        AssembledPrompt assembled = modelService.assemble(promptRequest(task, context));
        emitMemoryLoad(task, context, assembled);
        if (!assembled.memory().diagnostics().recoveryAllowed()) {
            return suspend(task, context, lease, "交接或检查点记忆降级，任务已安全挂起", sink);
        }
        AgentAction action = context.pendingActions.get(0);
        AgentTool tool = requireTool(action.toolName());
        int step = context.nextStep - 1;
        executionStore.claimWrite(task.taskId(), step, tool.name(), lease);
        ToolResult result = toolGateway.executeApproved(tool, new ToolCommand(task.taskId(), "step-" + step,
                action.arguments()), executionContext(task));
        if (invoked(result)) {
            executionStore.completeWrite(task.taskId(), step, lease);
        } else {
            executionStore.releaseWrite(task.taskId(), step, lease);
        }
        context.pendingActions.remove(0);
        recordTool(task, context, lease, step, "TOOL_CALL", action.toolName(), result);
        appendEvent(task, "TOOL_CALL", result.status().name(), result.errorCode(), context.turnId, step);
        if (ToolGateway.TOOL_TIMEOUT.equals(result.errorCode())) {
            appendEvent(task, "ERROR", "ERROR", result.errorCode(), context.turnId, step);
            return suspend(task, context, lease, "工具完成状态未知，禁止自动重试", sink);
        }
        return run(task, context, lease, true, sink);
    }

    private PromptRequest isolatedPromptRequest(AgentTask task, Context context) {
        return new PromptRequest(
                "ISOLATED_ACTION",
                "",
                "只输出面向用户的文本补全；不要调用工具、不要请求确认。",
                new MemoryQuery(task.userId(), task.sessionId(), task.taskId(), context.currentUserInput,
                        context.projectId, false, false),
                context.projectContext,
                null, List.of(), renderCurrentInput(context));
    }

    private String isolatedUserId(String sessionId) {
        String userId = sessionId == null || sessionId.isBlank() ? null : sessionService.userId(sessionId);
        if (userId != null && !userId.isBlank()) {
            return userId;
        }
        return DirectUserActionAdapter.anonymousUserId(sessionId == null ? "" : sessionId);
    }

    private static String isolatedTaskSession(String source) {
        String session = "direct:" + (source == null || source.isBlank() ? "ISOLATED" : source) + ":" + newId();
        return session.length() <= 64 ? session : session.substring(0, 64);
    }

    private PromptRequest promptRequest(AgentTask task, Context context) {
        String intent = context.originalRequest + " " + context.currentUserInput;
        StringBuilder project = new StringBuilder("scope=").append(context.scope)
                .append("; taskState=").append(task.state()).append("; nextStep=").append(context.nextStep);
        if (context.projectContext != null && !context.projectContext.isBlank()) {
            project.append('\n').append(context.projectContext);
        }
        return new PromptRequest(
                "UNIFIED_AGENT_LOOP",
                PromptRules.agentSystemRules(context.currentUserInput, context.projectContext),
                "每次只通过结构化动作推进；内部动作不得冒充用户可见回答；副作用必须服从权限与服务端恢复门。",
                new MemoryQuery(task.userId(), task.sessionId(), task.taskId(), intent,
                        context.projectId, false, false),
                project.toString(),
                productDocumentService.current(task.taskId()),
                context.toolResults, renderCurrentInput(context));
    }

    private String renderCurrentInput(Context context) {
        StringBuilder input = new StringBuilder("【原始需求】\n").append(context.originalRequest);
        for (Clarification clarification : context.clarifications) {
            input.append("\n【历史追问】").append(clarification.question())
                    .append("\n【用户回答】").append(clarification.answer());
        }
        input.append("\n【当前用户输入】\n").append(context.currentUserInput);
        if (context.pendingQuestion != null) {
            input.append("\n【当前等待回答的问题】\n").append(context.pendingQuestion);
        }
        if (context.protocolError != null) {
            input.append("\n【协议修正】上次输出非法：").append(context.protocolError)
                    .append("；请返回合法结构化动作。");
        }
        return input.toString();
    }

    private ToolExecutionContext executionContext(AgentTask task) {
        return new ToolExecutionContext(task.userId(), task.sessionId(), task.currentDocumentVersion(), false);
    }

    private AgentTool requireTool(String name) {
        return tools.stream().filter(tool -> tool.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown agent tool: " + name));
    }

    private void appendTurn(AgentTask task, Context context, String assistantContent, int step) {
        try {
            turnStore.appendTurn(task.userId(), task.sessionId(), new ShortTermTurn(
                    context.turnId, task.taskId(), context.currentUserInput, assistantContent, Instant.now(),
                    null, context.completedActions.stream().map(CompletedAction::summary).toList()));
            // 记忆写事件只记录 kind/count，不携带正文（短期记忆正文可能含敏感内容）。
            appendEvent(task, "MEMORY_WRITE", "OK", null, context.turnId, step, null,
                    objectMapper.createObjectNode().put("kind", "SHORT_TERM").put("count", 1));
        } catch (RuntimeException ex) {
            log.warn("short-term turn write degraded taskId={} step={} error={}",
                    task.taskId(), step, ex.toString());
            appendEvent(task, "MEMORY_WRITE", "DEGRADED", null, context.turnId, step, null,
                    objectMapper.createObjectNode().put("kind", "SHORT_TERM").put("degraded", true));
        }
    }

    private void requireHandoff(AgentTask task) {
        HandoffSnapshot handoff = handoffStore.requireRecoverable(task.taskId());
        if (!task.userId().equals(handoff.userId()) || !task.sessionId().equals(handoff.sessionId())) {
            throw new IllegalStateException("交接身份不匹配，禁止恢复");
        }
    }

    private AgentTask owned(String taskId, String sessionId) {
        AgentTask task = taskStore.getOwned(taskId, sessionId);
        if (task == null) {
            throw new IllegalArgumentException("任务不存在或不属于当前会话: " + taskId);
        }
        return task;
    }

    private String requireSessionUser(String sessionId) {
        String userId = sessionService.userId(sessionId);
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("session not found: " + sessionId);
        }
        return userId;
    }

    private AgentTaskView view(AgentTask task) {
        return taskStore.currentView(task.sessionId())
                .filter(view -> view.task().taskId().equals(task.taskId()))
                .orElseGet(() -> new AgentTaskView(task, null, taskStore.events(task.taskId())));
    }

    private boolean emitMeta(ResponseSink sink, AgentTask task, Context context) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("taskId", task.taskId());
        meta.put("turnId", context.turnId);
        meta.put("sessionId", task.sessionId());
        return sink.emit("meta", meta);
    }

    private void emitScope(ResponseSink sink, ScopeDecision decision) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("outOfScope", decision.outOfScope());
        payload.put("degraded", decision.degraded());
        payload.put("reason", decision.reason());
        sink.emit("scope", payload);
    }

    private void emitModelError(ResponseSink sink, String errorCode) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "ERROR");
        payload.put("errorCode", errorCode);
        sink.emit("model", payload);
    }

    private void emitModelSuccess(ResponseSink sink, ModelClient.Usage usage) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "OK");
        payload.put("usage", usage);
        sink.emit("model", payload);
    }

    private void appendEvent(AgentTask task, String type, String status, String errorCode,
                             String turnId, int step) {
        appendEvent(task, type, status, errorCode, turnId, step, null, stepMetadata(step));
    }

    private void appendEvent(AgentTask task, String type, String status, String errorCode,
                             String turnId, int step, Integer documentVersion) {
        appendEvent(task, type, status, errorCode, turnId, step, documentVersion, stepMetadata(step));
    }

    private void appendEvent(AgentTask task, String type, String status, String errorCode,
                             String turnId, int step, Integer documentVersion, JsonNode metadata) {
        taskStore.appendEvent(new AgentTaskEvent(newId(), task.taskId(), "step-" + step, documentVersion,
                TraceContext.traceId(), turnId, type, 0L, status, errorCode,
                metadata == null ? objectMapper.createObjectNode() : metadata, Instant.now()));
    }

    private JsonNode stepMetadata(int step) {
        return objectMapper.createObjectNode().put("step", step);
    }

    /**
     * 发射记忆加载事件。MEMORY_LOAD 只携带命中数量与截断标记（无正文）；
     * 存在降级原因时追加 MEMORY_DEGRADED，元数据直接以降级原因为字段名，值仅含异常类名前缀（已脱敏）。
     */
    private void emitMemoryLoad(AgentTask task, Context context, AssembledPrompt assembled) {
        MemoryDiagnostics diagnostics = assembled.memory().diagnostics();
        boolean degraded = !diagnostics.degradedReasons().isEmpty();
        ObjectNode loadMetadata = objectMapper.createObjectNode();
        loadMetadata.set("hitCounts", objectMapper.valueToTree(diagnostics.hitCounts()));
        loadMetadata.set("truncated", objectMapper.valueToTree(diagnostics.truncated()));
        appendEvent(task, "MEMORY_LOAD", degraded ? "DEGRADED" : "OK", null,
                context.turnId, context.nextStep, null, loadMetadata);
        if (degraded) {
            ObjectNode reasons = objectMapper.createObjectNode();
            diagnostics.degradedReasons().forEach(reasons::put);
            appendEvent(task, "MEMORY_DEGRADED", "DEGRADED", null,
                    context.turnId, context.nextStep, null, reasons);
        }
    }

    private boolean protocolFailed(Context context, String message) {
        context.protocolCorrections++;
        context.protocolError = message;
        return context.protocolCorrections > 2;
    }

    /**
     * 短确认词（“需要/好的/继续”等）默认指向上一条助手消息中的待选项：
     * 新任务开始时把上一轮助手消息带入当前输入，避免完成态追问被当成全新需求重新澄清。
     */
    private String continuationInput(String userId, String sessionId, String message) {
        if (!isShortConfirmation(message)) {
            return message;
        }
        try {
            return continuationInput(message, turnStore.loadTurns(userId, sessionId));
        } catch (RuntimeException ex) {
            log.warn("continuation context unavailable sessionId={} error={}", sessionId, ex.toString());
            return message;
        }
    }

    static String continuationInput(String message, List<ShortTermTurn> turns) {
        if (!isShortConfirmation(message) || turns == null || turns.isEmpty()) {
            return message;
        }
        String previous = turns.get(turns.size() - 1).assistantContent();
        if (previous == null || previous.isBlank()) {
            return message;
        }
        String excerpt = previous.length() <= CONTINUATION_EXCERPT_CHARS
                ? previous : previous.substring(previous.length() - CONTINUATION_EXCERPT_CHARS);
        return "【上一轮助手消息】\n" + excerpt + "\n\n【用户确认】" + message
                + "\n（请直接接续上一轮助手消息中提出的待选项或下一步，不要重新询问需求。）";
    }

    private static boolean isShortConfirmation(String message) {
        return message != null && SHORT_CONFIRMATION.matcher(message.trim()).matches();
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String newOwner() {
        return "exec-" + UUID.randomUUID().toString().replace("-", "");
    }

    private record Execution(AgentTask task, Context context, ExecutionLease lease, int step) {
    }

    private record AnswerPlan(AgentTask task, Context context, int step, boolean revision) {
    }

    private static final class TaskFailedException extends RuntimeException {
        private final AgentTask task;
        private final Context context;
        private final int step;

        private TaskFailedException(AgentTask task, Context context, int step, RuntimeException cause) {
            super(cause.getMessage(), cause);
            this.task = task;
            this.context = context;
            this.step = step;
        }
    }

    private static final class Context {
        private String originalRequest;
        private String currentUserInput;
        private String turnId;
        private String projectId;
        private String image;
        private String scope;
        private String projectContext;
        private boolean modelCompleted;
        private ModelClient.Usage lastUsage;
        private final List<Clarification> clarifications;
        private String pendingQuestion;
        private final List<ToolResult> toolResults;
        private int nextStep;
        private int modelTurns;
        private int protocolCorrections;
        private final List<CompletedAction> completedActions;
        private String protocolError;
        private final List<AgentAction> pendingActions;

        private Context(RuntimeCheckpoint checkpoint) {
            originalRequest = checkpoint.originalRequest();
            currentUserInput = checkpoint.currentUserInput();
            turnId = checkpoint.currentTurnId();
            projectId = checkpoint.projectId();
            image = checkpoint.image();
            scope = checkpoint.scope();
            projectContext = checkpoint.projectContext();
            clarifications = new ArrayList<>(checkpoint.clarifications());
            pendingQuestion = checkpoint.pendingQuestion();
            toolResults = new ArrayList<>(checkpoint.toolResults());
            nextStep = checkpoint.nextStep();
            modelTurns = checkpoint.modelTurns();
            protocolCorrections = checkpoint.protocolCorrections();
            completedActions = new ArrayList<>(checkpoint.completedActions());
            protocolError = checkpoint.protocolError();
            pendingActions = new ArrayList<>(checkpoint.pendingActions());
        }

        private RuntimeCheckpoint snapshot() {
            return new RuntimeCheckpoint(originalRequest, currentUserInput, turnId, projectId, image, scope,
                    projectContext, clarifications, pendingQuestion, toolResults, nextStep, modelTurns,
                    protocolCorrections, completedActions, protocolError, pendingActions);
        }
    }
}
