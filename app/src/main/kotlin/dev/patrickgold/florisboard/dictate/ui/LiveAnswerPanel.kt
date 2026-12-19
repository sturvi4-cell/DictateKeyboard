/*
 * Personal fork addition.
 */

package dev.patrickgold.florisboard.dictate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardReturn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.dictate.DictateController
import dev.patrickgold.florisboard.ime.input.LocalInputFeedbackController
import dev.patrickgold.florisboard.ime.keyboard.FlorisImeSizing
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.ime.theme.FlorisImeUi
import org.florisboard.lib.compose.stringRes
import org.florisboard.lib.snygg.ui.rememberSnyggThemeQuery

/**
 * A live prompt's answer, in the keys' place: selectable text that scrolls, and Copy / Insert / Close.
 * Takes the height of the keys so the keyboard does not jump while it is open.
 */
@Composable
fun LiveAnswerPanel(answer: String) {
    val context = LocalContext.current
    val style = rememberSnyggThemeQuery(FlorisImeUi.SmartbarCandidatesRow.elementName)
    val fg = style.foreground()
    var copied by remember(answer) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(FlorisImeSizing.keyboardUiHeight())
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = stringRes(R.string.dictate__live_answer_title),
            color = fg.copy(alpha = 0.7f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0x22808080))
                .padding(10.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            SelectionContainer {
                Text(text = answer, color = fg, fontSize = 15.sp)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnswerButton(
                icon = Icons.Default.ContentCopy,
                label = stringRes(if (copied) R.string.dictate__live_answer_copied else R.string.dictate__live_answer_copy),
                color = fg,
                modifier = Modifier.weight(1f),
            ) {
                DictateController.copyLiveAnswer(context)
                copied = true
            }
            AnswerButton(
                icon = Icons.Default.KeyboardReturn,
                label = stringRes(R.string.dictate__live_answer_insert),
                color = fg,
                modifier = Modifier.weight(1f),
            ) { DictateController.insertLiveAnswer(context) }
            AnswerButton(
                icon = Icons.Default.Close,
                label = stringRes(R.string.dictate__live_answer_close),
                color = fg,
                modifier = Modifier.weight(1f),
            ) { DictateController.dismissLiveAnswer() }
        }
    }
}

@Composable
private fun AnswerButton(
    icon: ImageVector,
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val inputFeedbackController = LocalInputFeedbackController.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0x33808080))
            .clickable {
                inputFeedbackController.keyPress(TextKeyData.UNSPECIFIED)
                onClick()
            }
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = label, color = color, fontSize = 14.sp, maxLines = 1)
    }
}
