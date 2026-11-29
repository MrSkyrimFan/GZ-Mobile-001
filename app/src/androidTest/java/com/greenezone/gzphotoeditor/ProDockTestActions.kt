package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.*

/** Exercises the current peer and inline layer routes while preserving inherited fixture intent. */
internal fun SemanticsNodeInteractionsProvider.openProTool(tool: String) {
    val name = when (tool) {
        "Layers", "Blend" -> "layers"
        "Select", "Select & mask" -> "select"
        "Mask" -> "mask"
        "Subject" -> "subject"
        "Transform" -> "move"
        "Paint" -> "paint"
        "Repair", "Clone & repair" -> "retouch"
        "Shapes", "Vector shapes" -> "style"
        "Adjustments" -> "grade"
        "Effects", "Layer effects" -> "pixel"
        "Canvas" -> "canvas"
        else -> error("Unexpected Pro tool: " + tool)
    }
    onNodeWithTag("workspace-tools").performTouchInput { click(center) }
    val peer = hasTestTag("pro-tool-" + name)
    onNodeWithTag("pro-tool-strip").performScrollToNode(peer)
    onNode(peer).assertIsDisplayed().performTouchInput { click(center) }
    if (tool == "Blend") {
        if (onAllNodesWithText("Layer properties", substring = false).fetchSemanticsNodes().isNotEmpty()) {
            onNodeWithText("Layer properties", substring = false).performScrollTo()
                .performTouchInput { click(center) }
        }
        onNodeWithTag("pro-layer-opacity").assertExists()
    } else if (tool == "Layers" &&
        onAllNodesWithText("Layer list", substring = false).fetchSemanticsNodes().isNotEmpty()) {
        onNodeWithText("Layer list", substring = false).performScrollTo()
            .performTouchInput { click(center) }
    }
}

internal fun SemanticsNodeInteractionsProvider.selectProLayer(name: String) {
    openProTool("Layers")
    onNode(hasText(name, substring = false) and hasAnyAncestor(hasTestTag("pro-layer-list")))
        .performScrollTo().performTouchInput { click(center) }
}
