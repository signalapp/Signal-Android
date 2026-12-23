package org.signal.fastlint.rules

import org.jetbrains.kotlin.psi.KtNamedFunction
import org.signal.fastlint.KotlinFileContext
import org.signal.fastlint.KtFunctionRule
import org.signal.fastlint.Reporter
import org.signal.fastlint.SourceSet

/**
 * Flags androidTest function names with spaces. D8 rejects them below API 30, which breaks the emulator test build.
 */
object AndroidTestMethodNameRule : KtFunctionRule {

  override val sourceSets: Set<SourceSet> = setOf(SourceSet.ANDROID_TEST)

  override fun onFunction(function: KtNamedFunction, context: KotlinFileContext, reporter: Reporter) {
    if (context.minSdk >= 30) {
      return
    }

    val name = function.name ?: return
    if (' ' !in name) {
      return
    }

    reporter.report(
      "AndroidTestMethodName",
      function,
      context.lineOf(function.textOffset),
      "Method names with spaces can't be dexed below API 30 (minSdk is ${context.minSdk}), so emulator tests fail to build. Use givenX_whenY_thenZ instead."
    )
  }
}
