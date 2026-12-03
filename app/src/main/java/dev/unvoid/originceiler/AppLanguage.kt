package dev.unvoid.originceiler

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.material3.Text as MaterialText

/**
 * 界面语言：只有简体中文。
 *
 * 界面仍然用英文原文书写，[Text] 在组合时逐条查 [CHINESE] 换成中文，因此各页面不必改字面量；
 * 词典里没有的条目（应用名、版本号、用户输入）原样显示。
 *
 * 早期版本在这里提供英语／俄语切换，并把选择记在 SharedPreferences 的 `app_language` 里。
 * 语言已固定，语言设置项、偏好键与俄语词典一并删除；旧版本留下的键不再被读取，可以忽略。
 */
fun tr(text: String): String {
    if (text.isEmpty()) return text
    CHINESE[text]?.let { return it }
    // 带占位符的句子：翻译固定部分，插入的值保持不变。
    CHINESE_TEMPLATES.firstNotNullOfOrNull { (pattern, chinese) ->
        pattern.matchEntire(text)?.let { match ->
            match.groupValues.drop(1).foldIndexed(chinese) { index, result, value ->
                result.replace("\$${index + 1}", value)
            }
        }
    }?.let { return it }
    return text
}

@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    style: TextStyle = LocalTextStyle.current
) = MaterialText(
    text = tr(text),
    modifier = modifier,
    color = color,
    fontSize = fontSize,
    fontStyle = fontStyle,
    fontWeight = fontWeight,
    fontFamily = fontFamily,
    letterSpacing = letterSpacing,
    textDecoration = textDecoration,
    textAlign = textAlign,
    lineHeight = lineHeight,
    overflow = overflow,
    softWrap = softWrap,
    maxLines = maxLines,
    minLines = minLines,
    onTextLayout = onTextLayout,
    style = style
)
