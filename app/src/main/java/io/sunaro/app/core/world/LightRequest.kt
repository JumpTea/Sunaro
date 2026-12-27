// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

/** Only live requests can be confirmed. This object is never serialized into a conversation. */
class LightConfirmation(
    val options: List<PhysicalNode>,
    val operation: LampOperation,
    val allowDefault: Boolean = false,
    val demo: Boolean = false
) {
    internal val window = ConfirmationWindow()
}

/** One explicit tap per preview. Elapsed time cannot be extended by changing the wall clock. */
internal class ConfirmationWindow(private val now: () -> Long = System::nanoTime) {
    private val created = now()
    private val consumed = java.util.concurrent.atomic.AtomicBoolean()
    fun claim() = consumed.compareAndSet(false, true) && now() - created in 0L until LIFETIME_MS * 1_000_000L

    companion object { const val LIFETIME_MS = 60_000L }
}

internal data class LightPlan(
    val options: List<PhysicalNode>,
    val operation: LampOperation,
    val direct: Boolean,
    val simple: Boolean = false
)

/** Only an explicitly picked, uniquely identifiable individual Home Assistant light can be a shortcut. */
@kotlinx.serialization.Serializable
data class DefaultLamp(val id: String, val name: String) {
    internal fun resolve(nodes: List<PhysicalNode>, home: HomeAssistantConfig): PhysicalNode? {
        if (!home.enabled) return null
        val lamp = nodes.singleOrNull { it.adapterId == "ha" && it.id == id } ?: return null
        if (lamp.name != name || lamp.connection != home.connection || !lamp.eligibleForDefault(nodes)) return null
        return lamp
    }
}

private val individualLight = Regex("light[.][a-z0-9_]+")
private val genericLight = Regex("(?:(?:所有|全部|全屋|全家|每一盏|一切)的?)?灯光?")

internal fun PhysicalNode.eligibleForDefault(nodes: List<PhysicalNode>): Boolean =
    adapterId == "ha" && lampAction() != null && individualLight.matches(id) &&
        state["group"] != "true" && name.isNotBlank() && safeDeviceName(name) &&
        !genericLight.matches(name.trim()) &&
        nodes.singleOrNull { it.adapterId == adapterId && it.id == id } == this &&
        nodes.singleOrNull { it.name.trim().equals(name.trim(), true) } == this

private fun safeDeviceName(value: String): Boolean {
    var offset = 0
    while (offset < value.length) {
        val code = value.codePointAt(offset)
        val type = Character.getType(code)
        if (Character.isISOControl(code) || type == Character.FORMAT.toInt() ||
            type == Character.SURROGATE.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
            type == Character.PARAGRAPH_SEPARATOR.toInt()) {
            return false
        }
        offset += Character.charCount(code)
    }
    return value.isNotEmpty()
}

/** Send the action the button explicitly offers even if a wall switch changed since discovery. */
internal fun PhysicalNode.lampAction(): LampOperation? = if (!isAvailableLamp()) null else when (state["state"]) {
    "on" -> LampOperation.OFF
    "off" -> LampOperation.ON
    else -> null
}

internal fun exampleLamp(nodes: List<PhysicalNode>): PhysicalNode? {
    val names = nodes.groupingBy { it.name.trim().lowercase() }.eachCount()
    return nodes.firstOrNull { lamp ->
        lamp.isAvailableLamp() && lamp.name.isNotBlank() && safeDeviceName(lamp.name) &&
            names[lamp.name.trim().lowercase()] == 1 &&
            planLights("打开${lamp.name}", listOf(lamp))?.direct == true
    }
}

private val nonCommands = listOf(
    "?", "？", "吗", "什么", "请问", "是否", "能否", "怎么", "如何", "为什么", "为何", "哪里", "哪盏",
    "几时", "能不能", "是不是", "行不行", "好不好", "可不可以", "有没有", "了没", "开没开", "关没关",
    "别", "不要", "不用", "不想", "不需要", "不许", "不准", "不开", "不关", "不打开", "没让", "没有让",
    "勿", "禁止", "取消", "假如", "如果"
)

internal fun isQuestionOrRefusal(text: String) = nonCommands.any { text.contains(it) }

// With no exact device match, avoid interpreting ordinary sentences ending in 灯 as commands.
private val commonLamp = Regex(
    "(?:(?:客厅|餐厅|卧室|主卧|次卧|书房|厨房|卫生间|浴室|玄关|门口|阳台|走廊|楼梯|卧房|房间|儿童房|床头|书桌|桌面|窗边|过道)的?)?" +
        "(?:台|吊|顶|吸顶|阅读|夜|小夜|壁|落地|床头|氛围|主|筒|射)?灯"
)

internal fun planLights(text: String, nodes: List<PhysicalNode>): LightPlan? {
    if (isQuestionOrRefusal(text)) return null
    val command = text.trim().trimEnd('。', '！', '!').removePrefix("请").trim().removePrefix("帮我").trim()
    val verbs = listOf("打开", "开启", "关闭", "关掉", "开", "关")
    val reverse = command.startsWith("把")
    val verb = verbs.firstOrNull {
        if (reverse) command.endsWith(it) else command.startsWith(it)
    } ?: return null
    val name = if (reverse) command.removePrefix("把").removeSuffix(verb).trim()
        else command.removePrefix(verb).trim().removePrefix("一下").trim()
    if (name.isBlank()) return null
    val operation = if (verb.startsWith("开") || verb == "打开") LampOperation.ON else LampOperation.OFF
    val exact = nodes.filter { it.name.trim().equals(name, true) }
    val generic = genericLight.matches(name)
    val matches = when {
        generic -> nodes
        exact.isNotEmpty() -> exact
        name.endsWith("灯") -> nodes.filter { it.name.contains(name) }
        else -> emptyList()
    }
    val lights = matches.filter { it.kind == NodeKind.LIGHT }
    // Even without a connection an explicit light command belongs to the local device path.
    if (lights.isEmpty() && !generic && !(exact.isEmpty() && commonLamp.matches(name))) return null
    val available = lights.filter { it.canControlLight() }
    val direct = !generic && exact.size == 1 && available.size == 1 &&
        available.single().state["group"] != "true"
    return LightPlan(available, operation, direct, command == "开灯" || command == "关灯")
}
