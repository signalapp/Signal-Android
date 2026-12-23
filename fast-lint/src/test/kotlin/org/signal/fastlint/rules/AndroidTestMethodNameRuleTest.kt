package org.signal.fastlint.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.fastlint.SourceSet
import org.signal.fastlint.ids
import org.signal.fastlint.lintAndroidTestKotlin
import org.signal.fastlint.lintKotlin
import java.io.File

class AndroidTestMethodNameRuleTest {

  @Test
  fun `androidTest function with spaces is flagged`() {
    val findings = lintAndroidTestKotlin(
      """
      class A {
        @Test
        fun `given a thing, when applied, then it works`() {}
      }
      """.trimIndent()
    )
    assertEquals(listOf("AndroidTestMethodName"), findings.ids())
    assertEquals(3, findings.single().line)
  }

  @Test
  fun `androidTest generic extension function with spaces is flagged`() {
    val findings = lintAndroidTestKotlin("class A { fun <T> String.`with spaces`(t: T) {} }")
    assertEquals(listOf("AndroidTestMethodName"), findings.ids())
  }

  @Test
  fun `androidTest function without spaces is not flagged`() {
    val findings = lintAndroidTestKotlin(
      """
      class A {
        fun givenAThing_whenApplied_thenItWorks() {}
        fun `backticksWithoutSpaces`() {}
      }
      """.trimIndent()
    )
    assertTrue(findings.isEmpty())
  }

  @Test
  fun `androidTest function with spaces is not flagged when minSdk allows it`() {
    val findings = lintAndroidTestKotlin("class A { fun `with spaces`() {} }", minSdk = 30)
    assertTrue(findings.isEmpty())
  }

  @Test
  fun `production function with spaces is not flagged`() {
    val findings = lintKotlin("class A { fun `with spaces`() {} }")
    assertTrue(findings.isEmpty())
  }

  @Test
  fun `production-only rules do not run on androidTest`() {
    val findings = lintAndroidTestKotlin(
      """
      import android.util.Log
      class A { fun f() { Log.d("literal", "m") } }
      """.trimIndent()
    )
    assertTrue(findings.isEmpty())
  }

  @Test
  fun `source set is detected from the path`() {
    assertEquals(SourceSet.ANDROID_TEST, SourceSet.of(File("/repo/app/src/androidTest/java/A.kt")))
    assertEquals(SourceSet.MAIN, SourceSet.of(File("/repo/app/src/main/java/A.kt")))
  }
}
