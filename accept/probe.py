"""Acceptance only, never merged. Has the test build say what the keyboard declares, in the log; changes nothing it decides."""
path = "app/src/main/kotlin/com/lumenopen/lumenbox/app/ui/KeyboardLanguage.kt"
source = open(path).read()
head = "internal fun currentKeyboardLanguage(context: Context): String? {\n"
assert head in source
probe = '''    run {
        val manager = context.getSystemService(InputMethodManager::class.java)
        val now = manager?.currentInputMethodSubtype
        @Suppress("DEPRECATION")
        val enabled = manager?.enabledInputMethodList?.joinToString { one -> one.packageName.substringAfterLast('.') + manager.getEnabledInputMethodSubtypeList(one, true).map { it.languageTag + "/" + it.locale + "/" + it.mode } }
        @Suppress("DEPRECATION")
        android.util.Log.i("accept-keyboard", "now=" + now?.let { it.languageTag + "/" + it.locale + "/" + it.mode + "/" + it.extraValue } + " enabled=" + enabled + " locales=" + android.os.LocaleList.getDefault())
    }
'''
open(path, "w").write(source.replace(head, head + probe))
