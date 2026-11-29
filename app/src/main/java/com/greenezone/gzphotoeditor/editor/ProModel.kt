diff --git a/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt b/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt
--- a/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt
+++ b/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt
@@ -49,14 +49,18 @@
     val coverage: ProMaskCoverage = ProMaskCoverage(),
     val enabled: Boolean = true,
     val subject: ProSubjectMatte? = null,
-    val colorRange: ProColorRangeMask? = null
+    val colorRange: ProColorRangeMask? = null,
+    val importedPixelMask: ProImportedPixelMask? = null
 ) {
     init {
         require(subject == null || subject.mask.basis == ProSubjectBasis(layerId, placementId, source))
         require(colorRange == null || (subject == null && colorRange.size == source.size))
-    }
-
-    internal val hasRasterCoverage: Boolean get() = subject != null || colorRange != null || coverage.strokes.isNotEmpty()
+        require(importedPixelMask == null ||
+            (subject == null && colorRange == null && importedPixelMask.size == source.size))
+    }
+
+    internal val hasRasterCoverage: Boolean get() =
+        subject != null || colorRange != null || importedPixelMask != null || coverage.strokes.isNotEmpty()
 }
 
 data class ProLayer(
@@ -339,6 +343,8 @@
         if (subjectSamples > MAX_SUBJECT_SAMPLES) return false
         val sampledPixels = document.layers.sumOf { it.paintedMask?.colorRange?.size?.pixelCount ?: 0L }
         if (sampledPixels > ProColorRangeMask.MAX_DOCUMENT_PIXELS) return false
+        val importedSamples = document.layers.sumOf { it.paintedMask?.importedPixelMask?.size?.pixelCount ?: 0L }
+        if (importedSamples > ProImportedPixelMask.MAX_DOCUMENT_SAMPLES) return false
         val layerRecipes = document.layers.mapNotNull { it.compoundMask?.selection }
         val recipes = layerRecipes + groups.mapNotNull { it.selection }
         return recipes.sumOf { it.operations.size } <= MAX_COMPOUND_OPERATIONS &&
