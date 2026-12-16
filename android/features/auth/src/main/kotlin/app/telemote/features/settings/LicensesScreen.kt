package app.telemote.features.settings

import android.content.res.AssetManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LoadingState
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the notices the app ships as an asset ([ThirdPartyNotices.ASSET_NAME], the app serves
 * `android/legal`) on [dispatcher]; null when the file is missing or unreadable.
 */
suspend fun ThirdPartyNotices.Companion.fromAssets(
    assets: AssetManager,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): ThirdPartyNotices? = withContext(dispatcher) { load { assets.open(ASSET_NAME) } }

/** Loads the notices from the app's assets. */
@Composable
fun rememberAssetNotices(): suspend () -> ThirdPartyNotices? {
    val assets = LocalContext.current.assets
    return remember(assets) { { ThirdPartyNotices.fromAssets(assets) } }
}

/**
 * The open-source licenses screen: the third-party notices that ship with the app
 * (`android/legal/THIRD_PARTY_NOTICES.md`), with every word unchanged. The notices are English legal
 * text and are not translated, so they are laid out left to right in every language and the license
 * texts are monospaced; only the title and the error come from the string resources.
 *
 * @param load reads the notices; the app's asset by default.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    load: suspend () -> ThirdPartyNotices? = rememberAssetNotices(),
) {
    val colors = TelemoteTheme.colors
    var content by remember { mutableStateOf<LicensesContent>(LicensesContent.Loading) }
    LaunchedEffect(load) {
        val notices = try {
            load()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        content = notices?.let(LicensesContent::Loaded) ?: LicensesContent.Unavailable
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_licenses_title)) },
                navigationIcon = { BackArrow(onBack, Modifier.testTag("settings.licenses.back")) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    titleContentColor = colors.textPrimary,
                ),
            )
        },
        containerColor = colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val area = Modifier
            .fillMaxSize()
            .padding(padding)
            .consumeWindowInsets(padding)
        when (val shown = content) {
            LicensesContent.Loading -> LoadingState(message = null, modifier = area)
            is LicensesContent.Loaded -> NoticesDocument(shown.notices, area)
            LicensesContent.Unavailable -> Box(modifier = area.padding(Tokens.Spacing.md.dp)) {
                InlineToast(
                    style = ToastStyle.Error,
                    message = stringResource(R.string.settings_licenses_unavailable),
                    modifier = Modifier.fillMaxWidth().testTag("settings.licenses.error"),
                )
            }
        }
    }
}

/** What the licenses screen shows. */
private sealed interface LicensesContent {
    data object Loading : LicensesContent

    data class Loaded(val notices: ThirdPartyNotices) : LicensesContent

    data object Unavailable : LicensesContent
}

/** The notices as a document: the title and introduction, then each component's heading, details and license text. */
@Composable
private fun NoticesDocument(notices: ThirdPartyNotices, modifier: Modifier) {
    val colors = TelemoteTheme.colors
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        LazyColumn(
            modifier = modifier.testTag("settings.licenses.content"),
            contentPadding = PaddingValues(Tokens.Spacing.md.dp),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        ) {
            notices.title?.let { title ->
                item(key = "title") {
                    Text(
                        text = title,
                        style = Tokens.Typography.title2.textStyle,
                        color = colors.textPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                }
            }
            items(notices.introduction) { NoticeBlockView(it) }
            notices.sections.forEachIndexed { index, section ->
                item(key = "section.$index") {
                    Text(
                        text = section.title,
                        style = Tokens.Typography.headline.textStyle,
                        color = colors.textPrimary,
                        modifier = Modifier
                            .padding(top = Tokens.Spacing.md.dp)
                            .testTag("settings.licenses.section")
                            .semantics { heading() },
                    )
                }
                items(section.blocks) { NoticeBlockView(it) }
            }
        }
    }
}

/** One block of the notices: a heading, a paragraph or list item (code spans are monospaced) or a license text. */
@Composable
private fun NoticeBlockView(block: NoticeBlock) {
    val colors = TelemoteTheme.colors
    val body = Tokens.Typography.callout.textStyle
    when (block) {
        is NoticeBlock.Heading -> Text(
            text = block.text,
            style = Tokens.Typography.subheadline.textStyle.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        is NoticeBlock.Paragraph -> Text(text = inlineCode(block.text), style = body, color = colors.textSecondary)
        is NoticeBlock.Bullet -> Row(
            modifier = Modifier.padding(start = (block.level * Tokens.Spacing.md).dp),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        ) {
            Text(
                text = if (block.level == 0) "•" else "◦",
                style = body,
                color = colors.textSecondary,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Text(text = inlineCode(block.text), style = body, color = colors.textSecondary)
        }
        is NoticeBlock.Preformatted -> LicenseText(block.text)
    }
}

/**
 * A license text in a monospaced font. Running text wraps to the screen width (lines the author
 * wrapped by hand are joined first); a layout such as an ASCII box keeps its spacing and scrolls
 * sideways. Each paragraph is its own text, so TalkBack can move through it; the text can be
 * selected and copied.
 */
@Composable
private fun LicenseText(text: String) {
    val colors = TelemoteTheme.colors
    val shape = RoundedCornerShape(Tokens.Radius.md.dp)
    val style = Tokens.Typography.footnote.textStyle.copy(fontFamily = FontFamily.Monospace)
    SelectionContainer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface, shape)
                .padding(Tokens.Spacing.md.dp)
                .testTag("settings.licenses.text"),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        ) {
            ThirdPartyNotices.paragraphs(text).forEach { paragraph ->
                when (paragraph) {
                    is LicenseParagraph.Prose -> Text(text = paragraph.text, style = style, color = colors.textPrimary)
                    is LicenseParagraph.Verbatim -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        Text(text = paragraph.text, style = style, color = colors.textPrimary, softWrap = false)
                    }
                }
            }
        }
    }
}

/**
 * [text] with its Markdown code spans (`` `like this` ``) set in a monospaced font and their
 * backticks removed. A backtick without a partner stays as it is; other Markdown stays as written
 * (the notices use none).
 */
internal fun inlineCode(text: String): AnnotatedString =
    buildAnnotatedString {
        var index = 0
        while (index < text.length) {
            val open = text.indexOf('`', index)
            val close = if (open < 0) -1 else text.indexOf('`', open + 1)
            if (close < 0) {
                append(text.substring(index))
                break
            }
            append(text.substring(index, open))
            withStyle(CODE_STYLE) { append(text.substring(open + 1, close)) }
            index = close + 1
        }
    }

private val CODE_STYLE = SpanStyle(fontFamily = FontFamily.Monospace)
