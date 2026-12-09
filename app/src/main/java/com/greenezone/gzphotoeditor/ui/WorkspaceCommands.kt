package com.greenezone.gzphotoeditor.ui

/** Presentation only: each native workspace owns the action and its availability. */
enum class WorkspaceCommandId {
    NEW, OPEN_MEDIA, OPEN_SECONDARY_MEDIA, OPEN_TERTIARY_MEDIA, OPEN_PROJECT, OPEN_OPENRASTER, OPEN_PSD, OPEN_EMBEDDED_PRO, OPEN_LINKED_PRO, SAVE, SAVE_AS, EXPORT, EXPORT_SHARPENED_PNG, EXPORT_HDR_PQ_PNG, EXPORT_ALTERNATE, EXPORT_OPENRASTER, EXPORT_PSD, EXPORT_EMBEDDED_PRO, EXPORT_LINKED_PRO, PREVIEW_OUTPUT, RESET, DELETE, HELP, ADD_PHOTOS, OPEN_CATALOG, OPEN_HDR, OPEN_FOCUS, FOCUS_MAP, OPEN_PANORAMA, PANORAMA_PLACEMENT, REVIEW_FRAMING, VERIFY_GIF_SOURCE, RECOVER_COLLAGE, RECOVER_COLLAGE_TILE, RESUME_COLLAGE_CHILD, EXPORT_EMBEDDED_COLLAGE, RECOVER_GIF, VIEW_DNG_PREVIEW, OPEN_CAMERA_RAW, OPEN_NIKON_D2H_RAW, OPEN_EMBEDDED_GIF, EXPORT_EMBEDDED_GIF, REGULAR_PHOTO_PACKAGES, OPEN_CANON_350D_RAW, OPEN_CANON_450D_RAW, OPEN_CANON_400D_RAW, OPEN_CANON_40D_RAW, OPEN_HDR_PQ_PNG, OPEN_CANON_30D_RAW, EXPORT_DISPLAY_P3_PNG, OPEN_CANON_1000D_RAW, EXPORT_SHARPENED_DISPLAY_P3_PNG, OPEN_CANON_20D_RAW, EXPORT_RESIZED_PRECISION, OPEN_SONY_A7S_III_RAW, OPEN_CANON_500D_RAW
}

data class WorkspaceCommand(
    val id: WorkspaceCommandId,
    val label: String,
    val enabled: Boolean = true,
    val disabledReason: String? = null,
    val onInvoke: () -> Unit
)

/** Source actions precede common commands and retain the caller's order. */
internal fun WorkspaceCommandId.optionsPosition(): Int = when (this) {
    WorkspaceCommandId.NEW, WorkspaceCommandId.OPEN_MEDIA, WorkspaceCommandId.OPEN_SECONDARY_MEDIA,
    WorkspaceCommandId.OPEN_CAMERA_RAW, WorkspaceCommandId.OPEN_NIKON_D2H_RAW,
    WorkspaceCommandId.OPEN_TERTIARY_MEDIA, WorkspaceCommandId.OPEN_HDR, WorkspaceCommandId.OPEN_FOCUS,
    WorkspaceCommandId.OPEN_PANORAMA,
    WorkspaceCommandId.ADD_PHOTOS -> 0
    WorkspaceCommandId.OPEN_PROJECT, WorkspaceCommandId.OPEN_OPENRASTER, WorkspaceCommandId.OPEN_PSD,
    WorkspaceCommandId.OPEN_CATALOG, WorkspaceCommandId.FOCUS_MAP,
    WorkspaceCommandId.PANORAMA_PLACEMENT, WorkspaceCommandId.REVIEW_FRAMING, WorkspaceCommandId.VERIFY_GIF_SOURCE,
    WorkspaceCommandId.RECOVER_COLLAGE, WorkspaceCommandId.RECOVER_COLLAGE_TILE, WorkspaceCommandId.RESUME_COLLAGE_CHILD,
    WorkspaceCommandId.RECOVER_GIF, WorkspaceCommandId.OPEN_EMBEDDED_GIF -> 1
    WorkspaceCommandId.SAVE -> 2
    WorkspaceCommandId.SAVE_AS -> 3
    WorkspaceCommandId.EXPORT, WorkspaceCommandId.EXPORT_SHARPENED_PNG, WorkspaceCommandId.EXPORT_HDR_PQ_PNG,
    WorkspaceCommandId.EXPORT_ALTERNATE,
    WorkspaceCommandId.EXPORT_OPENRASTER, WorkspaceCommandId.EXPORT_PSD,
    WorkspaceCommandId.EXPORT_EMBEDDED_COLLAGE, WorkspaceCommandId.EXPORT_EMBEDDED_GIF,
    WorkspaceCommandId.REGULAR_PHOTO_PACKAGES, WorkspaceCommandId.PREVIEW_OUTPUT -> 4
    WorkspaceCommandId.RESET -> 5
    WorkspaceCommandId.DELETE -> 6
    WorkspaceCommandId.HELP -> 7
    WorkspaceCommandId.VIEW_DNG_PREVIEW -> 8
    WorkspaceCommandId.OPEN_CANON_350D_RAW, WorkspaceCommandId.OPEN_CANON_400D_RAW,
    WorkspaceCommandId.OPEN_CANON_450D_RAW, WorkspaceCommandId.OPEN_CANON_40D_RAW,
    WorkspaceCommandId.OPEN_CANON_30D_RAW, WorkspaceCommandId.OPEN_CANON_1000D_RAW,
    WorkspaceCommandId.OPEN_CANON_20D_RAW, WorkspaceCommandId.OPEN_SONY_A7S_III_RAW,
    WorkspaceCommandId.OPEN_CANON_500D_RAW -> 9
    WorkspaceCommandId.OPEN_EMBEDDED_PRO, WorkspaceCommandId.OPEN_LINKED_PRO,
    WorkspaceCommandId.EXPORT_EMBEDDED_PRO, WorkspaceCommandId.EXPORT_LINKED_PRO -> 9
    WorkspaceCommandId.OPEN_HDR_PQ_PNG -> 10
    WorkspaceCommandId.EXPORT_DISPLAY_P3_PNG, WorkspaceCommandId.EXPORT_SHARPENED_DISPLAY_P3_PNG,
    WorkspaceCommandId.EXPORT_RESIZED_PRECISION -> 11
}
