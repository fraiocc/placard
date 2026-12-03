package cc.fraio.placard.core.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent

fun Component.plainText(): String {
    if (this is TextComponent && children().isEmpty()) return content()
    return buildString { appendPlainText(this@plainText, this) }
}

private fun appendPlainText(component: Component, out: StringBuilder) {
    if (component is TextComponent) {
        out.append(component.content())
    }
    for (child in component.children()) {
        appendPlainText(child, out)
    }
}
