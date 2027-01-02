package dev.mutwakil.androidide.git.ui

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.mutwakil.androidide.R
import java.util.Date

private val Rounded = RoundedCornerShape(4.dp)

@Composable
fun Label(
	text: String,
	modifier: Modifier = Modifier,
	style: TextStyle = GitTheme.text,
	color: Color = style.color,
	maxLines: Int = 1,
) {
	Text(text, modifier, color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Icon(
	icon: GitIcon,
	modifier: Modifier = Modifier,
	description: String? = null,
) {
	Image(icon.vector(GitTheme.colors.isDark), description, modifier.size(16.dp))
}

/**
 * A button of a toolbar. It is larger than in Android Studio, as a finger is than a mouse pointer. One that turns
 * something on and off has a [selected].
 */
@Composable
fun ToolButton(
	icon: GitIcon,
	description: String,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	selected: Boolean? = null,
	onClick: () -> Unit,
) {
	val colors = GitTheme.colors
	Box(
		modifier
			.size(36.dp)
			.clip(RoundedCornerShape(8.dp))
			.background(if (selected == true) colors.selection else Color.Transparent)
			.then(
				if (selected == null) {
					Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
				} else {
					Modifier.toggleable(selected, enabled = enabled, role = Role.Switch) { onClick() }
				},
			).semantics { contentDescription = description },
		contentAlignment = Alignment.Center,
	) {
		Icon(icon, Modifier.alpha(if (enabled) 1f else 0.4f))
	}
}

@Composable
fun VerticalLine(modifier: Modifier = Modifier) {
	Box(modifier.padding(horizontal = 4.dp).size(1.dp, 20.dp).background(GitTheme.colors.separator))
}

@Composable
fun HorizontalLine(modifier: Modifier = Modifier) {
	Box(modifier.fillMaxWidth().height(1.dp).background(GitTheme.colors.separator))
}

/** The tabs of a tool window, with a line under the selected one. */
@Composable
fun Tab(
	title: String,
	selected: Boolean,
	modifier: Modifier = Modifier,
	onClick: () -> Unit,
) {
	val colors = GitTheme.colors
	Box(
		modifier
			.heightIn(min = 40.dp)
			.selectable(selected, role = Role.Tab, onClick = onClick)
			.drawBehind {
				if (selected) {
					val height = 3.dp.toPx()
					drawRoundRect(
						colors.accent,
						Offset(8.dp.toPx(), size.height - height),
						Size(size.width - 16.dp.toPx(), height),
						CornerRadius(height),
					)
				}
			}.padding(horizontal = 12.dp),
		contentAlignment = Alignment.Center,
	) {
		Label(title, color = if (selected) colors.foreground else colors.secondary)
	}
}

@Composable
fun GitButton(
	text: String,
	modifier: Modifier = Modifier,
	primary: Boolean = false,
	enabled: Boolean = true,
	onClick: () -> Unit,
) {
	val colors = GitTheme.colors
	Box(
		modifier
			.defaultMinSize(minWidth = 72.dp, minHeight = 36.dp)
			.clip(Rounded)
			.background(if (primary && enabled) colors.accent else Color.Transparent)
			.border(1.dp, if (primary && enabled) colors.accent else colors.border, Rounded)
			.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
			.padding(horizontal = 14.dp, vertical = 6.dp),
		contentAlignment = Alignment.Center,
	) {
		Label(
			text,
			color =
				when {
					!enabled -> colors.disabled
					primary -> Color.White
					else -> colors.foreground
				},
		)
	}
}

@Composable
fun Link(
	text: String,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	onClick: () -> Unit,
) {
	Label(
		text,
		modifier
			.clip(Rounded)
			.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
			.padding(horizontal = 4.dp, vertical = 8.dp),
		color = if (enabled) GitTheme.colors.link else GitTheme.colors.disabled,
	)
}

@Composable
private fun CheckMark(
	state: ToggleableState,
	enabled: Boolean,
	modifier: Modifier = Modifier,
) {
	val colors = GitTheme.colors
	val on = state != ToggleableState.Off
	Box(
		modifier
			.alpha(if (enabled) 1f else 0.4f)
			.size(16.dp)
			.clip(RoundedCornerShape(3.dp))
			.background(if (on) colors.accent else colors.background)
			.border(1.dp, if (on) colors.accent else colors.secondary, RoundedCornerShape(3.dp))
			.drawBehind {
				val stroke = 1.6.dp.toPx()
				when (state) {
					ToggleableState.On -> {
						drawLine(Color.White, Offset(size.width * .25f, size.height * .53f), Offset(size.width * .43f, size.height * .7f), stroke, StrokeCap.Round)
						drawLine(Color.White, Offset(size.width * .43f, size.height * .7f), Offset(size.width * .75f, size.height * .32f), stroke, StrokeCap.Round)
					}

					ToggleableState.Indeterminate -> {
						drawLine(Color.White, Offset(size.width * .28f, size.height / 2), Offset(size.width * .72f, size.height / 2), stroke, StrokeCap.Round)
					}

					ToggleableState.Off -> {
						Unit
					}
				}
			},
	)
}

/** A check box without a label, for the rows of a tree. */
@Composable
fun TreeCheckBox(
	state: ToggleableState,
	description: String,
	enabled: Boolean = true,
	onClick: () -> Unit,
) {
	Box(
		Modifier
			.size(32.dp)
			.triStateToggleable(state, enabled = enabled, role = Role.Checkbox, onClick = onClick)
			.semantics { contentDescription = description },
		contentAlignment = Alignment.Center,
	) {
		CheckMark(state, enabled)
	}
}

@Composable
fun CheckBox(
	text: String,
	checked: Boolean,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	onChange: (Boolean) -> Unit,
) {
	Row(
		modifier
			.clip(Rounded)
			.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
			.padding(vertical = 8.dp, horizontal = 2.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		CheckMark(ToggleableState(checked), enabled)
		Label(text, color = if (enabled) GitTheme.colors.foreground else GitTheme.colors.disabled, maxLines = 3)
	}
}

@Composable
fun RadioButton(
	text: String,
	selected: Boolean,
	modifier: Modifier = Modifier,
	explanation: String? = null,
	onClick: () -> Unit,
) {
	val colors = GitTheme.colors
	Row(
		modifier
			.fillMaxWidth()
			.clip(Rounded)
			.selectable(selected, role = Role.RadioButton, onClick = onClick)
			.padding(vertical = 6.dp, horizontal = 2.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
	) {
		Box(
			Modifier
				.padding(top = 1.dp)
				.size(16.dp)
				.border(if (selected) 5.dp else 1.dp, if (selected) colors.accent else colors.secondary, CircleShape),
		)
		Column {
			Label(text)
			if (explanation != null) Label(explanation, style = GitTheme.small, maxLines = 4)
		}
	}
}

@Composable
fun TextInput(
	value: String,
	onChange: (String) -> Unit,
	modifier: Modifier = Modifier,
	placeholder: String = "",
	singleLine: Boolean = true,
	isError: Boolean = false,
	isPassword: Boolean = false,
	icon: GitIcon? = null,
	textStyle: TextStyle = GitTheme.text,
	transformation: VisualTransformation = VisualTransformation.None,
	imeAction: ImeAction = ImeAction.Default,
	onImeAction: () -> Unit = {},
) {
	val colors = GitTheme.colors
	val interactions = remember { MutableInteractionSource() }
	val isFocused by interactions.collectIsFocusedAsState()
	val border =
		when {
			isError -> colors.error
			isFocused -> colors.accent
			else -> colors.border
		}
	BasicTextField(
		value = value,
		onValueChange = onChange,
		modifier = modifier,
		textStyle = textStyle,
		singleLine = singleLine,
		interactionSource = interactions,
		cursorBrush = SolidColor(colors.foreground),
		visualTransformation = if (isPassword) PasswordVisualTransformation() else transformation,
		keyboardOptions = KeyboardOptions(keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text, imeAction = imeAction),
		keyboardActions = KeyboardActions { onImeAction() },
		decorationBox = { field ->
			Row(
				Modifier
					.defaultMinSize(minHeight = 36.dp)
					.background(colors.content, Rounded)
					.border(if (isFocused || isError) 2.dp else 1.dp, border, Rounded)
					.padding(horizontal = 9.dp, vertical = 8.dp),
				verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
			) {
				if (icon != null) {
					Icon(icon)
					Spacer(Modifier.width(6.dp))
				}
				Box(Modifier.weight(1f)) {
					if (value.isEmpty()) Label(placeholder, style = textStyle, color = colors.disabled)
					field()
				}
			}
		},
	)
}

/** An entry of a [Menu]. */
sealed interface MenuItem {
	data class Action(
		val text: String,
		val icon: GitIcon? = null,
		val enabled: Boolean = true,
		val checked: Boolean = false,
		val onClick: () -> Unit,
	) : MenuItem

	data class Header(
		val text: String,
	) : MenuItem

	data object Separator : MenuItem
}

/** A popup menu. Its items are only made when it opens. */
@Composable
fun Menu(
	expanded: Boolean,
	onDismiss: () -> Unit,
	offset: DpOffset = DpOffset.Zero,
	items: () -> List<MenuItem>,
) {
	val colors = GitTheme.colors
	DropdownMenu(
		expanded = expanded,
		onDismissRequest = onDismiss,
		offset = offset,
		shape = RoundedCornerShape(8.dp),
		containerColor = colors.background,
		border = BorderStroke(1.dp, colors.border),
	) {
		val shown = remember(expanded) { items() }
		for (item in shown) MenuRow(item, onDismiss)
	}
}

@Composable
private fun MenuRow(
	item: MenuItem,
	onDismiss: () -> Unit,
) {
	val colors = GitTheme.colors
	when (item) {
		is MenuItem.Separator -> {
			HorizontalLine(Modifier.padding(vertical = 4.dp, horizontal = 8.dp).widthIn(max = 320.dp))
		}

		is MenuItem.Header -> {
			Label(item.text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp).widthIn(max = 320.dp), style = GitTheme.small)
		}

		is MenuItem.Action -> {
			Row(
				Modifier
					.widthIn(min = 200.dp, max = 340.dp)
					.fillMaxWidth()
					.clickable(enabled = item.enabled, role = Role.Button) {
						onDismiss()
						item.onClick()
					}.heightIn(min = 40.dp)
					.padding(horizontal = 12.dp, vertical = 6.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Box(Modifier.width(24.dp)) {
					when {
						item.checked -> CheckMark(ToggleableState.On, item.enabled)
						item.icon != null -> Icon(item.icon, Modifier.alpha(if (item.enabled) 1f else 0.4f))
					}
				}
				Label(item.text, color = if (item.enabled) colors.foreground else colors.disabled, maxLines = 2)
			}
		}
	}
}

/** A [ToolButton] that opens a menu. */
@Composable
fun MenuButton(
	icon: GitIcon,
	description: String,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	items: () -> List<MenuItem>,
) {
	var expanded by remember { mutableStateOf(false) }
	Box(modifier) {
		ToolButton(icon, description, enabled = enabled) { expanded = true }
		Menu(expanded, { expanded = false }, items = items)
	}
}

/** A filter of the log: a name with a menu, and its value once one is chosen. */
@Composable
fun FilterChip(
	name: String,
	value: String?,
	onClear: () -> Unit,
	onClick: () -> Unit,
) {
	val colors = GitTheme.colors
	Row(
		Modifier
			.clip(Rounded)
			.clickable(role = Role.Button, onClick = onClick)
			.heightIn(min = 36.dp)
			.padding(horizontal = 6.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(2.dp),
	) {
		if (value == null) {
			Label(name, color = colors.secondary)
			Icon(GitIcons.ChevronDown)
		} else {
			Label("$name: ", color = colors.secondary)
			Label(value, Modifier.widthIn(max = 160.dp))
			Icon(
				GitIcons.CloseSmall,
				Modifier.clip(CircleShape).clickable(onClick = onClear),
				stringResource(R.string.git_clear_filter),
			)
		}
	}
}

/** A button that shows the chosen one of several values, and lets the user choose another. */
@Composable
fun <T> ComboBox(
	value: T,
	values: List<T>,
	name: (T) -> String,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	onChange: (T) -> Unit,
) {
	val colors = GitTheme.colors
	var expanded by remember { mutableStateOf(false) }
	Box(modifier) {
		Row(
			Modifier
				.clip(Rounded)
				.border(1.dp, colors.border, Rounded)
				.clickable(enabled = enabled, role = Role.DropdownList) { expanded = true }
				.heightIn(min = 36.dp)
				.padding(horizontal = 9.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Label(name(value), Modifier.weight(1f, fill = false), color = if (enabled) colors.foreground else colors.disabled)
			Spacer(Modifier.width(6.dp))
			Icon(GitIcons.ChevronDown)
		}
		Menu(expanded, { expanded = false }) {
			values.map { item -> MenuItem.Action(name(item), checked = item == value) { onChange(item) } }
		}
	}
}

/** A row that can be selected, with a menu that a long press opens. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectableRow(
	modifier: Modifier = Modifier,
	selected: Boolean = false,
	background: Color = Color.Transparent,
	onLongClick: (() -> Unit)? = null,
	onClick: () -> Unit,
	content: @Composable RowScope.() -> Unit,
) {
	Row(
		modifier
			.fillMaxWidth()
			.background(if (selected) GitTheme.colors.selection else background)
			.semantics { this.selected = selected }
			.combinedClickable(onLongClick = onLongClick, onClick = onClick),
		verticalAlignment = Alignment.CenterVertically,
		content = content,
	)
}

@Composable
fun CenteredText(
	text: String,
	modifier: Modifier = Modifier,
	content: @Composable () -> Unit = {},
) {
	Column(
		modifier.verticalScroll(rememberScrollState()).padding(24.dp),
		verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		Text(text, style = GitTheme.text, color = GitTheme.colors.secondary, textAlign = TextAlign.Center)
		content()
	}
}

/** A thin bar that shows how much of a task is done, or that it goes on if [fraction] is null. */
@Composable
fun ProgressBar(
	fraction: Float?,
	modifier: Modifier = Modifier,
) {
	val colors = GitTheme.colors
	if (fraction == null) {
		LinearProgressIndicator(modifier.height(3.dp), colors.accent, colors.separator)
	} else {
		LinearProgressIndicator({ fraction }, modifier.height(3.dp), colors.accent, colors.separator, drawStopIndicator = {})
	}
}

/** The date and time of [time], short, as the device is set to show them. */
@Composable
fun shortDate(time: Long): String {
	val context = LocalContext.current
	return remember(time, context) {
		val date = Date(time)
		"${DateFormat.getDateFormat(context).format(date)} ${DateFormat.getTimeFormat(context).format(date)}"
	}
}
