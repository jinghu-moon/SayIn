package seeyuer.sayin.imageeditor.model

import androidx.compose.runtime.Immutable
import kotlin.math.max
import kotlin.math.min

@Immutable
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun normalized(): NormalizedRect = NormalizedRect(
        left = min(left, right).coerceIn(0f, 1f),
        top = min(top, bottom).coerceIn(0f, 1f),
        right = max(left, right).coerceIn(0f, 1f),
        bottom = max(top, bottom).coerceIn(0f, 1f),
    )

    fun contains(u: Float, v: Float, slop: Float = 0f): Boolean =
        u >= left - slop && u <= right + slop && v >= top - slop && v <= bottom + slop

    companion object {
        val Full = NormalizedRect(0f, 0f, 1f, 1f)
    }
}

enum class EditorTool {
    Brush,
    RedactRect,
    Mosaic,
    Crop,
    Arrow,
    Text,
}

enum class MosaicMode {
    Brush,
    Rect,
    Eraser,
}

enum class CropAspectRatio(val ratio: Float?) {
    Free(null),
    Square(1f),
    FourThree(4f / 3f),
    SixteenNine(16f / 9f),
}

/**
 * 所有 EditOp 均锚定在原图（未应用用户旋转）归一化空间 [0f, 1f]^2。
 * widthRatio 为相对原图短边 min(srcW, srcH) 的比例，保证预览与原图烘焙笔触一致。
 */
@Immutable
sealed interface EditOp {
    val id: Long

    @Immutable
    data class Arrow(
        override val id: Long,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val colorArgb: Int,
        val widthRatio: Float,
    ) : EditOp

    @Immutable
    data class Text(
        override val id: Long,
        val x: Float,
        val y: Float,
        val text: String,
        val colorArgb: Int,
        val sizeRatio: Float,
        val boxWidthRatio: Float = .55f,
        val boxHeightRatio: Float = 0f,
        val rotationDegrees: Float = 0f,
    ) : EditOp

    @Immutable
    data class BrushStroke(
        override val id: Long,
        val colorArgb: Int,
        val widthRatio: Float,
        /** 交替打包的归一化坐标 [u0, v0, u1, v1, ...] */
        val points: FloatArray,
    ) : EditOp {
        override fun equals(other: Any?): Boolean =
            this === other || (other is BrushStroke &&
                id == other.id &&
                colorArgb == other.colorArgb &&
                widthRatio == other.widthRatio &&
                points.contentEquals(other.points))

        override fun hashCode(): Int {
            var result = id.hashCode()
            result = 31 * result + colorArgb
            result = 31 * result + widthRatio.hashCode()
            result = 31 * result + points.contentHashCode()
            return result
        }
    }

    @Immutable
    data class RedactRect(
        override val id: Long,
        val colorArgb: Int,
        val rect: NormalizedRect,
        val cornerRadiusRatio: Float = 0.016f,
        val rotationDegrees: Float = 0f,
    ) : EditOp

    @Immutable
    sealed interface MosaicOp : EditOp {
        @Immutable
        data class Stroke(
            override val id: Long,
            val widthRatio: Float,
            val points: FloatArray,
            val isEraser: Boolean = false,
        ) : MosaicOp {
            override fun equals(other: Any?): Boolean =
                this === other || (other is Stroke &&
                    id == other.id &&
                    widthRatio == other.widthRatio &&
                    isEraser == other.isEraser &&
                    points.contentEquals(other.points))

            override fun hashCode(): Int {
                var result = id.hashCode()
                result = 31 * result + widthRatio.hashCode()
                result = 31 * result + isEraser.hashCode()
                result = 31 * result + points.contentHashCode()
                return result
            }
        }

        @Immutable
        data class Rect(
            override val id: Long,
            val rect: NormalizedRect,
            val rotationDegrees: Float = 0f,
        ) : MosaicOp
    }
}

@Immutable
data class ImageEditSpec(
    /** 顺时针旋转 90° 的次数，始终归一化到 0..3 */
    val rotationQuarterTurns: Int = 0,
    /** 锚定在原图归一化空间的裁剪区域 */
    val cropRect: NormalizedRect = NormalizedRect.Full,
    val ops: List<EditOp> = emptyList(),
) {
    val normalizedTurns: Int get() = ((rotationQuarterTurns % 4) + 4) % 4

    val isModified: Boolean
        get() = normalizedTurns != 0 || cropRect != NormalizedRect.Full || ops.isNotEmpty()
}

/**
 * 基于不可变快照的轻量 Undo/Redo 历史栈（单份 spec 仅数 KB）。
 */
class EditHistory(
    initial: ImageEditSpec = ImageEditSpec(),
    private val maxDepth: Int = 50,
) {
    private val undoStack = ArrayDeque<ImageEditSpec>()
    private val redoStack = ArrayDeque<ImageEditSpec>()

    var current: ImageEditSpec = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun commit(next: ImageEditSpec): ImageEditSpec {
        if (next == current) return current
        undoStack.addLast(current)
        while (undoStack.size > maxDepth) undoStack.removeFirst()
        redoStack.clear()
        current = next
        return current
    }

    fun undo(): ImageEditSpec? {
        val prev = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(current)
        current = prev
        return current
    }

    fun redo(): ImageEditSpec? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(current)
        current = next
        return current
    }
}
