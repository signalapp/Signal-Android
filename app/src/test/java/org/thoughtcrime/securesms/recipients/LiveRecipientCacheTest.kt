package org.thoughtcrime.securesms.recipients

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class LiveRecipientCacheTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private val neverRunningExecutor = Executor { }

  @Test
  fun `recipients are unresolved without a warm`() {
    val alice = recipients.createRecipient("Alice")
    val cache = LiveRecipientCache(neverRunningExecutor)

    assertThat(cache.getLive(alice).get().isResolving).isTrue()
  }

  @Test
  fun `warm resolves the given recipients in one pass`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    val cache = LiveRecipientCache(neverRunningExecutor)

    cache.warm(listOf(alice, bob))

    assertThat(cache.getLive(alice).get().isResolving).isFalse()
    assertThat(cache.getLive(alice).get().profileName.givenName).isEqualTo("Alice")
    assertThat(cache.getLive(bob).get().isResolving).isFalse()
  }
}
