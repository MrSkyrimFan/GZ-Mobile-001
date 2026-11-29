diff --git a/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProStore.kt b/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProStore.kt
--- a/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProStore.kt
+++ b/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProStore.kt
@@ -48,6 +48,7 @@
     private const val BACKDROP_GRADIENT_VERSION = 29
     private const val BRUSH_TEXTURE_VERSION = 30
     private const val HARMONIC_FILL_VERSION = 31
+    private const val IMPORTED_PIXEL_MASK_VERSION = 32
     private const val BACKDROP_GRADIENT = "backdropGradient"
     private const val AUTHORED_HEAL = "authoredHeal"
     private const val GROUP_COMPOSITING = "compositing"
@@ -100,6 +101,7 @@
         .apply {
             subject?.let { put(ProSubjectMatteCodec.FIELD, ProSubjectMatteCodec.encode(it)) }
             colorRange?.let { put(ProColorRangeCodec.FIELD, ProColorRangeCodec.encode(it)) }
+            importedPixelMask?.let { put(ProImportedPixelMaskCodec.FIELD, ProImportedPixelMaskCodec.encode(it)) }
         }
 
     private fun exactInteger(value: Any, allowed: LongRange): Long {
@@ -132,6 +134,7 @@
         var subjectSamples = 0L
         var hasSubjectDefringe = false
         var sampledPixels = 0L
+        var importedSamples = 0L
 
         fun countPaint(mask: JSONObject, strict: Boolean) {
             paintPoints += ProMaskStrokeCodec.validateBudget(mask.getJSONArray("strokes"), strict)
@@ -173,6 +176,17 @@
                     sampledPixels += ProColorRangeCodec.validateBudget(mask.getJSONObject(ProColorRangeCodec.FIELD), source.size)
                     require(sampledPixels <= ProColorRangeMask.MAX_DOCUMENT_PIXELS)
                 }
+                if (mask.has(ProImportedPixelMaskCodec.FIELD)) {
+                    require(version >= IMPORTED_PIXEL_MASK_VERSION && !mask.has(ProSubjectMatteCodec.FIELD) &&
+                        !mask.has(ProColorRangeCodec.FIELD))
+                    val source = mask.readPaintedSource()
+                    require(layer.get("kind") == ProLayerKind.IMAGE.name && layer.get(LAYER_ID) == mask.get("layer"))
+                    require(layer.getJSONObject("sourcePlacement").get("id") == mask.get("placement") &&
+                        layer.getJSONObject("sourceSize").readPaintedSourceSize() == source.size)
+                    importedSamples += ProImportedPixelMaskCodec.validateBudget(
+                        mask.getJSONObject(ProImportedPixelMaskCodec.FIELD), source.size)
+                    require(importedSamples <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES)
+                }
             }
             layer.optJSONObject(EFFECT_STACK)?.getJSONArray("instances")?.let { instances ->
                 for (position in 0 until instances.length()) {
@@ -188,6 +202,7 @@
         if (version == SUBJECT_MASK_VERSION) require(subjectSamples > 0)
         if (version == SUBJECT_DEFRINGE_VERSION) require(hasSubjectDefringe)
         if (version == COLOR_RANGE_VERSION) require(sampledPixels > 0L)
+        if (version == IMPORTED_PIXEL_MASK_VERSION) require(importedSamples > 0L)
         if (version < GROUP_MASK_VERSION || roots == null) return
         fun countGroupMasks(nodes: JSONArray, depth: Int) {
             require(depth <= ProLayerTree.MAX_GROUP_DEPTH + 1 &&
@@ -384,8 +399,11 @@
         val colorRange = if (has(ProColorRangeCodec.FIELD)) {
             ProColorRangeCodec.decodeAfterPreflight(getJSONObject(ProColorRangeCodec.FIELD), source.size)
         } else null
-        return ProPaintedMask(get("id") as String, layer, placement, source, coverage, get("enabled") as Boolean,
-            subject, colorRange)
+        val imported = if (has(ProImportedPixelMaskCodec.FIELD)) {
+            ProImportedPixelMaskCodec.decodeAfterPreflight(getJSONObject(ProImportedPixelMaskCodec.FIELD), source.size)
+        } else null
+        return ProPaintedMask(get("id") as String, layer, placement, source, coverage, get("enabled") as Boolean,
+            subject, colorRange, imported)
     }
 
     private fun List<ProLayerNode>.toHierarchyJson(): JSONArray = JSONArray().also { encoded ->
@@ -569,6 +587,7 @@
         val pixelGeometry = document.canvasSize != null || document.layers.any { it.sourceSize != null }
         return JSONObject().apply {
             put("version", when {
+                document.layers.any { it.paintedMask?.importedPixelMask != null } -> IMPORTED_PIXEL_MASK_VERSION
                 document.layers.any { layer ->
                     layer.authoredClone?.recipe?.operations?.any { it.kind == ProCloneOperationKind.HARMONIC_FILL } == true
                 } -> HARMONIC_FILL_VERSION
@@ -688,7 +707,7 @@
     private fun decode(obj: JSONObject, recoverLegacyRecipe: Boolean): ProDocument? {
         return try {
             val version = obj.optInt("version", -1)
-            if (version !in 1..HARMONIC_FILL_VERSION) return null
+            if (version !in 1..IMPORTED_PIXEL_MASK_VERSION) return null
             val array = obj.optJSONArray("layers") ?: return null
             if (version == SIZED_CANVAS_VERSION) return readSizedCanvas(obj, array)
             if (array.length() !in 1..ProMath.MAX_LAYERS) return null
@@ -908,7 +927,8 @@
         val baseline = reset?.let {
             if (it.optBoolean("empty")) {
                 if (it.usesLayerHierarchy() || it.usesSubjectWire() || it.usesEffectWire() ||
-                    it.usesSizedCanvasWire() || it.usesAuthoredRefinementWire() || it.usesCubicWire() || it.usesAuthoredRepairWire() || it.usesAdvancedPrecisionWire() || it.usesColorRangeWire() || it.usesLiquifyWire() || it.usesBrushDynamicsWire() || it.usesBackdropGradientWire()) return null
+                    it.usesSizedCanvasWire() || it.usesAuthoredRefinementWire() || it.usesCubicWire() || it.usesAuthoredRepairWire() || it.usesAdvancedPrecisionWire() || it.usesColorRangeWire() || it.usesLiquifyWire() || it.usesBrushDynamicsWire() ||
+                    it.usesBackdropGradientWire() || it.usesImportedPixelMaskWire()) return null
                 ProDocument(
                     aspect = value(it.optString("aspect"), ProAspect.SQUARE),
                     background = value(it.optString("background"), ProBackground.WHITE),
@@ -922,7 +942,7 @@
         if (baseline == null && reset?.let {
                 it.usesLayerHierarchy() || it.has(SAVED_SELECTIONS) || it.usesSubjectWire() ||
                     it.usesEffectWire() || it.usesSizedCanvasWire() || it.usesAuthoredRefinementWire() || it.usesCubicWire() || it.usesAuthoredRepairWire() || it.usesAdvancedPrecisionWire() || it.usesColorRangeWire() || it.usesLiquifyWire() ||
-                    it.usesBrushDynamicsWire() || it.usesBackdropGradientWire()
+                    it.usesBrushDynamicsWire() || it.usesBackdropGradientWire() || it.usesImportedPixelMaskWire()
             } == true) return null
         // A legacy or unreadable optional baseline must never clear the user's saved work.
         return SavedProject(document, baseline ?: document)
@@ -1271,13 +1291,22 @@
         return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(BACKDROP_GRADIENT) == true }
     }
 
+    private fun JSONObject.usesImportedPixelMaskWire(): Boolean {
+        if (optInt("version", -1) == IMPORTED_PIXEL_MASK_VERSION) return true
+        val layers = optJSONArray("layers") ?: return false
+        return (0 until layers.length()).any { index ->
+            layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.has(ProImportedPixelMaskCodec.FIELD) == true
+        }
+    }
+
     private fun readProjectObject(reader: JsonReader, allowLegacyTrailing: Boolean = false): JSONObject? {
         var repeatedName = false
         val root = readProjectValue(reader, 0) { repeatedName = true } as? JSONObject ?: return null
         fun JSONObject.requiresStrictWire() = usesLayerHierarchy() || usesSubjectWire() || usesEffectWire() ||
             usesSizedCanvasWire() || usesAuthoredRefinementWire() || usesCubicWire() || usesAuthoredRepairWire() ||
             usesAdvancedPrecisionWire() || usesColorRangeWire() || usesLiquifyWire() || usesBrushDynamicsWire() ||
-            usesBackdropGradientWire() || optInt("version", -1) in COMPOUND_MASK_VERSION..GROUP_MASK_VERSION
+            usesBackdropGradientWire() || usesImportedPixelMaskWire() ||
+            optInt("version", -1) in COMPOUND_MASK_VERSION..GROUP_MASK_VERSION
         val strict = root.requiresStrictWire() || root.optJSONObject(RESET_DOCUMENT)?.requiresStrictWire() == true
         if (strict && repeatedName) return null
         if ((strict || !allowLegacyTrailing) && reader.peek() != JsonToken.END_DOCUMENT) return null
