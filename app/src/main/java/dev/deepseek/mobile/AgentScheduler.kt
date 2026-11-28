package dev.deepseek.mobile

import org.json.JSONObject

internal data class Delegation(
    val goal: String,
    val inputs: String,
    val tools: Set<String>,
    val difficulty: String,
    val tokens: Int,
) {
    companion object {
        fun from(args: JSONObject): Delegation {
            val goal = args.getString("task").trim()
            val inputs = args.optString("inputs")
            require(goal.isNotBlank() && goal.length + inputs.length <= 100_000) { "委派目标为空或输入过大" }
            val supplied = args.optJSONArray("tools")
            val tools = (0 until (supplied?.length() ?: 0)).map { supplied!!.getString(it) }.toSet()
            val tokens =
                maxOf(args.optInt("context_tokens", 0), (goal + inputs).toByteArray().size + 2048)
            return Delegation(goal, inputs, tools, args.optString("difficulty"), tokens)
        }
    }
}

internal object AgentScheduler {
    private val complex =
        Regex(
            "跨文件|架构|复杂推理|根因|权衡|cross.file|root cause|trade.off|architect",
            RegexOption.IGNORE_CASE,
        )
    private val simple = Regex("提取|清单|列出|摘录|extract|enumerate|list\\b", RegexOption.IGNORE_CASE)

    fun choose(
        policy: ConnectionPolicy,
        job: Delegation,
        permittedTools: Set<String>,
        fixed: String = "",
    ): ConnectedModel {
        require(permittedTools.containsAll(job.tools)) { "任务未获准使用所需工具，请由主 Agent 处理或说明缺少的能力" }
        val desired =
            when {
                complex.containsMatchIn(job.goal) || job.difficulty == "complex" -> 2
                simple.containsMatchIn(job.goal) || job.difficulty == "simple" -> 0
                else -> 1
            }
        return policy.models
            .filter {
                it.agent &&
                    it.authorized &&
                    it.connection.available() &&
                    it.contextKnown &&
                    it.model.context >= job.tokens &&
                    (fixed.isEmpty() || fixed == it.ref) &&
                    job.tools.all { tool ->
                        tool != Operation.VISION.method ||
                            it.allows(Operation.VISION) ||
                            policy.target(Operation.VISION) != null
                    }
            }
            .minWithOrNull(
                compareBy<ConnectedModel> { kotlin.math.abs(it.tier - desired) }
                    .thenBy { it.ref },
            ) ?: error("没有满足当前许可、上下文和工具要求的子 Agent。请由主 Agent 自行处理，无法完成时说明缺少的能力。")
    }
}
