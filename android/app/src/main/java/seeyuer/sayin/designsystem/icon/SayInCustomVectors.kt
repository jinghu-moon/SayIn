package seeyuer.sayin.designsystem.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

internal object SayInCustomVectors {
    val TextSend: ImageVector by lazy {
        outline("SayIn.sayin-text-send",
            "M11 3h-5a3 3 0 0 0 -3 3v12a3 3 0 0 0 3 3h12a3 3 0 0 0 3 -3v-5",
            "M16 3h5v5",
            "M7 9h8l6 -6",
            "M7 15h10"
        )
    }

    val Broom: ImageVector by lazy {
        outline("SayIn.sayin-broom",
            "M20 4l-8 8",
            "M10 10l4 4",
            "M10 10l-2 2c-1.4 1.4 -1.5 4 -4 6l2 2c3 0 5 -1 6 -2l2 -4",
            "M8 17l-1.8 2.8"
        )
    }

    val Share: ImageVector by lazy {
        outline("SayIn.sayin-share",
            "M3 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "M15 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "M15 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "M8.59 13.51l6.83 3.98",
            "M15.41 6.51l-6.82 3.98"
        )
    }

    val Ai: ImageVector by lazy {
        outline("SayIn.sayin-ai",
            "M6 18.8v-10.1a3.5 3.5 0 0 1 7 0v10.1",
            "M6 12h7",
            "M18 5.2v13.6"
        )
    }

    val AppIcon: ImageVector by lazy {
        outline("SayIn.app-icon",
            "M7 3h10a4 4 0 0 1 4 4v10a4 4 0 0 1 -4 4h-10a4 4 0 0 1 -4 -4v-10a4 4 0 0 1 4 -4z",
            "M12 7l5 5l-5 5l-5 -5z"
        )
    }

    private fun outline(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach { path ->
                addPath(
                    pathData = PathParser().parsePathString(path).toNodes(),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}
