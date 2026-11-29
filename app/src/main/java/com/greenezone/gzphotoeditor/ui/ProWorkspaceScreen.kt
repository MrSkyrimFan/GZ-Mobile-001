diff --git a/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt b/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt
--- a/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt
+++ b/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt
@@ -1241,8 +1241,11 @@
             notice = "Apply or clear the current selection before opening Color range."
             return
         }
-        if (layer.mask != null || layer.compoundMask != null || layer.paintedMask?.subject != null) {
-            notice = "Remove the existing selection mask before applying Color range."
+        if (layer.mask != null || layer.compoundMask != null || layer.paintedMask?.subject != null ||
+            layer.paintedMask?.importedPixelMask != null) {
+            notice = if (layer.paintedMask?.importedPixelMask != null) {
+                "Use Mask to edit the imported PSD pixel mask."
+            } else "Remove the existing selection mask before applying Color range."
             return
         }
         val size = layer.sourceSize
@@ -3547,7 +3550,7 @@
         section == ProSection.SUBJECT && !showLiquify && it.liquify == null &&
             it.kind == ProLayerKind.IMAGE && it.layerId != null && it.nativePlacementId != null && it.sourceSize != null && it.visible && it.opacity > 0f &&
             it.mask == null && it.compoundMask == null && it.paintedMask?.colorRange == null &&
-            canEditLayer(selected)
+            it.paintedMask?.importedPixelMask == null && canEditLayer(selected)
     }
     LaunchedEffect(subjectSourceLayer, composedContentRevision, ownerId, saveTarget.workId) {
         clearSubjectDraft()
@@ -5704,6 +5707,8 @@
                                                 unavailable = when {
                                                     active.kind != ProLayerKind.IMAGE -> "Choose a photo layer."
                                                     active.liquify != null -> "Clear this photo’s Liquify strokes before extracting its subject."
+                                                    active.paintedMask?.importedPixelMask != null ->
+                                                        "Use Mask to edit the imported PSD pixel mask."
                                                     active.mask != null || active.compoundMask != null ->
                                                         "Remove the current selection mask before extracting the subject."
                                                     !active.visible || active.opacity == 0f -> "Show this photo layer first."
