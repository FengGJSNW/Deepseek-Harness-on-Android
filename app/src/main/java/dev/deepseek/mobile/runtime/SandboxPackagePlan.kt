package dev.deepseek.mobile.runtime

/**
 * Match the complete apk transaction against the signed archives staged for an existing instance.
 */
internal fun checkCommonToolMigrationPlan(output: String, archives: List<String>) {
    val files = archives.map { it.substringAfterLast('/') }.toSet()
    val step = Regex("""^\s*\(\s*\d+\s*/\s*\d+\s*\)\s+(.+)$""")
    val install = Regex("""Installing (\S+) \((\S+)\)""")
    val actions =
        output.lineSequence().mapNotNull { step.matchEntire(it)?.groupValues?.get(1) }.toList()
    check(actions.isNotEmpty()) { "无法确认 Alpine 安装计划，已保留现有软件包" }
    for (action in actions) {
        val match = install.matchEntire(action)
        check(match != null) { "Alpine 需要修改已有软件包，已保留现有版本：$action" }
        val (name, version) = match.destructured
        check("$name-$version.apk" in files) { "离线仓库缺少本实例所需的 $name-$version.apk" }
    }
}
