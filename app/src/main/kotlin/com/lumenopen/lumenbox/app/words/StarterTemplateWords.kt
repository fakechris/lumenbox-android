package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.StarterTemplateId
import com.lumenopen.lumenbox.conversation.StarterTemplateSummary

/**
 * The words of the starter templates built into core (`INV-2764`): core keeps only the id, this
 * file supplies the title, the summary, the prompt and the category from
 * `values/starter_template_strings.xml` and `values-zh/starter_template_strings.xml`. A template
 * a server added keeps the words the server gave it.
 */

@StringRes
internal fun StarterTemplateId.titleRes(): Int = when (this) {
    StarterTemplateId.DAILY_BRIEF -> R.string.starter_template_daily_brief_title
    StarterTemplateId.CODE_DIAGNOSE -> R.string.starter_template_code_diagnose_title
    StarterTemplateId.DOC_DIGEST -> R.string.starter_template_doc_digest_title
}

@StringRes
internal fun StarterTemplateId.summaryRes(): Int = when (this) {
    StarterTemplateId.DAILY_BRIEF -> R.string.starter_template_daily_brief_summary
    StarterTemplateId.CODE_DIAGNOSE -> R.string.starter_template_code_diagnose_summary
    StarterTemplateId.DOC_DIGEST -> R.string.starter_template_doc_digest_summary
}

@StringRes
internal fun StarterTemplateId.promptRes(): Int = when (this) {
    StarterTemplateId.DAILY_BRIEF -> R.string.starter_template_daily_brief_prompt
    StarterTemplateId.CODE_DIAGNOSE -> R.string.starter_template_code_diagnose_prompt
    StarterTemplateId.DOC_DIGEST -> R.string.starter_template_doc_digest_prompt
}

@StringRes
internal fun StarterTemplateId.categoryRes(): Int = when (this) {
    StarterTemplateId.DAILY_BRIEF -> R.string.starter_template_daily_brief_category
    StarterTemplateId.CODE_DIAGNOSE -> R.string.starter_template_code_diagnose_category
    StarterTemplateId.DOC_DIGEST -> R.string.starter_template_doc_digest_category
}

fun StarterTemplateId.title(context: Context): String = context.getString(titleRes())

@Composable
fun StarterTemplateId.title(): String = stringResource(titleRes())

fun StarterTemplateId.summary(context: Context): String = context.getString(summaryRes())

@Composable
fun StarterTemplateId.summary(): String = stringResource(summaryRes())

fun StarterTemplateId.prompt(context: Context): String = context.getString(promptRes())

@Composable
fun StarterTemplateId.prompt(): String = stringResource(promptRes())

fun StarterTemplateId.category(context: Context): String = context.getString(categoryRes())

@Composable
fun StarterTemplateId.category(): String = stringResource(categoryRes())

/** A template's title: a built-in's from resources by id, a server template's its own. */
fun StarterTemplateSummary.displayTitle(context: Context): String =
    StarterTemplateId.fromId(id)?.title(context) ?: title

@Composable
fun StarterTemplateSummary.displayTitle(): String =
    StarterTemplateId.fromId(id)?.title() ?: title

/** A template's summary, or null where there is nothing to show, as the card showed it. */
fun StarterTemplateSummary.displaySummary(context: Context): String? {
    val builtIn = StarterTemplateId.fromId(id)
    if (builtIn != null) return builtIn.summary(context).takeIf { it.isNotBlank() }
    return summary?.takeIf { it.isNotBlank() }
}

@Composable
fun StarterTemplateSummary.displaySummary(): String? {
    val builtIn = StarterTemplateId.fromId(id)
    if (builtIn != null) return builtIn.summary().takeIf { it.isNotBlank() }
    return summary?.takeIf { it.isNotBlank() }
}

/** A template's category, or null where there is none, as the card showed it. */
@Composable
fun StarterTemplateSummary.displayCategory(): String? {
    val builtIn = StarterTemplateId.fromId(id)
    if (builtIn != null) return builtIn.category()
    return category?.takeIf { it.isNotBlank() }
}

/** The prompt a template fills the composer with: a built-in's from resources by id. */
fun StarterTemplateSummary.displayPrompt(context: Context): String =
    StarterTemplateId.fromId(id)?.prompt(context) ?: promptTemplate

@Composable
fun StarterTemplateSummary.displayPrompt(): String =
    StarterTemplateId.fromId(id)?.prompt() ?: promptTemplate
